package com.copycat.chess

import android.content.Context
import ai.onnxruntime.*
import com.github.bhlangonijr.chesslib.*
import com.github.bhlangonijr.chesslib.move.Move
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.nio.IntBuffer
import java.security.MessageDigest
import kotlin.math.exp

/** Local inference adapter. Model format is the historical 5M export tested in the browser. */
internal class MaiaEngine private constructor(private val session:OrtSession):AutoCloseable{
    private val env=OrtEnvironment.getEnvironment()
    private val shape=(session.inputInfo.getValue("tokens").info as TensorInfo).shape
    private val channels=shape.last().toInt()
    init{require(shape.size==3&&shape[1]==64L&&channels==97){"Unsupported Maia token tensor"}}
    private fun ratingTensor(name:String,rating:Int):OnnxTensor {
        val info=session.inputInfo.getValue(name).info as TensorInfo
        val v=rating.coerceIn(600,2600)
        return when(info.type){
            OnnxJavaType.FLOAT->OnnxTensor.createTensor(env,FloatBuffer.wrap(floatArrayOf(v.toFloat())),longArrayOf(1))
            OnnxJavaType.INT64->OnnxTensor.createTensor(env,LongBuffer.wrap(longArrayOf(v.toLong())),longArrayOf(1))
            OnnxJavaType.INT32->OnnxTensor.createTensor(env,IntBuffer.wrap(intArrayOf(v)),longArrayOf(1))
            else->error("Unsupported Maia rating input "+info.type)
        }
    }
    private fun rawPolicy(history:List<String>,self:Int,opponent:Int):FloatArray{
        require(history.isNotEmpty())
        val data=FloatArray(64*channels)
        val actual=history.takeLast(8)
        val padded=List(8-actual.size){actual.first()}+actual
        padded.forEachIndexed { h,fen->
            val board=Board();board.loadFromFen(fen)
            val black=board.sideToMove==Side.BLACK
            for(s in squares){
                val p=board.getPiece(s)
                if(p==Piece.NONE)continue
                val kind=listOf("PAWN","KNIGHT","BISHOP","ROOK","QUEEN","KING").indexOf(p.kind())
                require(kind>=0)
                val sq=if(black)s.ordinal xor 56 else s.ordinal
                val enemy=if(p.belongs(board.sideToMove))0 else 6
                data[sq*channels+h*12+enemy+kind]=1f
            }
        }
        OnnxTensor.createTensor(env,FloatBuffer.wrap(data),longArrayOf(1,64,channels.toLong())).use{tokens->
            ratingTensor("self_elo",self).use{rating->
                ratingTensor("opponent_elo",opponent).use{opp->
                    session.run(mapOf("tokens" to tokens,"self_elo" to rating,"opponent_elo" to opp)).use{res->
                        val logits=(res.get("move_logits").get().value as Array<*>).first() as FloatArray
                        require(logits.size==4352)
                        return logits.copyOf()
                    }
                }
            }
        }
    }
    @Synchronized fun policy(history:List<String>,legal:List<Move>,self:Int,opponent:Int):Map<Move,Double>{
        val logits=rawPolicy(history,self,opponent)
        val side=if(history.last().split(' ')[1]=="b")Side.BLACK else Side.WHITE
        val scores=legal.associateWith{m->logits[index(m,side)].toDouble()}
        val max=scores.values.maxOrNull()?:return emptyMap()
        require(max.isFinite())
        val weights=scores.mapValues{exp(it.value-max)}
        val sum=weights.values.sum()
        require(sum>0&&sum.isFinite())
        return weights.mapValues{it.value/sum}
    }
    // Reference: Mobile Maia browser fixtures for the pinned historical 5M model.
    // A mismatched encoder or model is never treated as a valid Maia opponent.
    fun verifyReference(){
        val fens=listOf(
            "r3rk2/1p1n1ppQ/p3p3/4q1N1/7P/8/PP3PP1/3R2K1 b - h3 0 22",
            "r3rk2/1p3ppQ/p3pn2/4q1N1/7P/8/PP3PP1/3R2K1 w - - 1 23",
            "r3rk1Q/1p3pp1/p3pn2/4q1N1/7P/8/PP3PP1/3R2K1 b - - 2 23",
            "r3rknQ/1p3pp1/p3p3/4q1N1/7P/8/PP3PP1/3R2K1 w - - 3 24",
            "r3rknQ/1p1R1pp1/p3p3/4q1N1/7P/8/PP3PP1/6K1 b - - 4 24",
            "r4knQ/1p1Rrpp1/p3p3/4q1N1/7P/8/PP3PP1/6K1 w - - 5 25",
            "r4knQ/1p1RrppN/p3p3/4q3/7P/8/PP3PP1/6K1 b - - 6 25",
            "r3k1nQ/1p1RrppN/p3p3/4q3/7P/8/PP3PP1/6K1 w - - 7 26"
        )
        val indices=intArrayOf(0,2176,4216,4351)
        val expected=floatArrayOf(7.081994f,9.184613f,22.340746f,9.428119f)
        val actual=rawPolicy(fens,1600,1600)
        require(indices.indices.all{kotlin.math.abs(actual[indices[it]]-expected[it])<.002f}){"Maia reference mismatch"}
    }
    @Synchronized override fun close(){session.close()}
    companion object{
        private const val URL_5M="https://raw.githubusercontent.com/Dash1971/maia-chess-android/4e80de9402f6d1944d6582d7a6ab09b8b33fe223/assets/models/maia3-5m.onnx"
        private const val SHA="ddae2aa893b5ca7ec94d24178871f1c337d09fd72ff38abe8d76b8ecf08cb942"
        fun file(context:Context)=File(context.filesDir,"maia3-5m.onnx")
        private fun hash(file:File):String{
            val md=MessageDigest.getInstance("SHA-256")
            file.inputStream().use{input->val bytes=ByteArray(65536);while(true){val n=input.read(bytes);if(n<0)break;md.update(bytes,0,n)}}
            return md.digest().joinToString(""){"%02x".format(it.toInt() and 255)}
        }
        @Synchronized fun download(context:Context){
            val out=file(context)
            if(out.exists()&&hash(out)==SHA)return
            val tmp=File(context.filesDir,"maia3-5m.part")
            val conn=URL(URL_5M).openConnection() as HttpURLConnection
            conn.connectTimeout=20000;conn.readTimeout=60000
            try{
                if(conn.responseCode!=200)throw IOException("Maia download HTTP "+conn.responseCode)
                conn.inputStream.use{input->tmp.outputStream().use{output->
                    val bytes=ByteArray(65536);var total=0L
                    while(true){val n=input.read(bytes);if(n<0)break;total+=n;if(total>21346652L)throw IOException("Unexpected model size");output.write(bytes,0,n)}
                }}
                if(tmp.length()!=21346652L||hash(tmp)!=SHA)throw IOException("Maia model verification failed")
                if(!tmp.renameTo(out))throw IOException("Cannot install model")
            }finally{conn.disconnect();tmp.delete()}
        }
        fun open(context:Context):MaiaEngine{
            val f=file(context)
            require(f.exists()){"Maia model has not been downloaded"}
            val env=OrtEnvironment.getEnvironment()
            val session=OrtSession.SessionOptions().use{options->options.setIntraOpNumThreads(1);options.setInterOpNumThreads(1);env.createSession(f.absolutePath,options)}
            return try{MaiaEngine(session).also{it.verifyReference()}}catch(e:Exception){session.close();throw e}
        }
        fun index(m:Move,side:Side):Int{
            val f=if(side==Side.BLACK)m.from.ordinal xor 56 else m.from.ordinal
            val t=if(side==Side.BLACK)m.to.ordinal xor 56 else m.to.ordinal
            if(m.promotion==Piece.NONE)return f*64+t
            val p=listOf("QUEEN","ROOK","BISHOP","KNIGHT").indexOf(m.promotion.kind())
            require(p>=0)
            return 4096+((f%8)*8+t%8)*4+p
        }
    }
}
