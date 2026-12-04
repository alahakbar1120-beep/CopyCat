package com.copycat.chess

import android.content.Context
import com.github.bhlangonijr.chesslib.Board
import com.github.bhlangonijr.chesslib.move.Move
import java.io.File
import java.io.Closeable
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Local UCI evaluator for offline replica analysis and candidate scoring. Never provides player hints. */
internal class Stockfish private constructor(private val process:Process):Closeable{
    private val lines=LinkedBlockingQueue<String>(4096)
    private val output=process.outputStream.bufferedWriter()
    private val reader=thread(isDaemon=true,name="copycat-uci"){
        runCatching{process.inputStream.bufferedReader().use{r->
            while(true){val line=r.readLine()?:break;if(!lines.offer(line)){lines.poll();lines.offer(line)}}
        }}
    }
    private fun send(s:String){output.write(s);output.newLine();output.flush()}
    private fun until(timeoutMs:Long,accept:(String)->Boolean):String{
        val end=System.nanoTime()+timeoutMs*1000000
        while(true){
            val left=(end-System.nanoTime())/1000000
            if(left<=0)error("Stockfish response timeout")
            val line=lines.poll(left,TimeUnit.MILLISECONDS)?:error("Stockfish response timeout")
            if(accept(line))return line
        }
    }
    fun init(){
        send("uci");until(10000){it=="uciok"}
        send("setoption name Threads value 1")
        send("setoption name Hash value 16")
        send("isready");until(10000){it=="readyok"}
    }
    /** Centipawns from side to move; mate scores are bounded for stable statistics. */
    @Synchronized fun evaluate(fen:String,nodes:Int=1800,rootMove:String?=null):Int?{
        require(!fen.contains('\n')&&!fen.contains('\r'))
        require(rootMove==null||rootMove.matches(Regex("[a-h][1-8][a-h][1-8][qrbn]?")))
        send("position fen "+fen)
        send("go nodes "+nodes.coerceIn(100,30000)+(rootMove?.let{" searchmoves $it"}?:""))
        var value:Int?=null
        until(5000){line->
            if(line.startsWith("info ")&&!line.contains("lowerbound")&&!line.contains("upperbound")){
                val m=Regex("""\bscore (cp|mate) (-?\d+)""").find(line)
                if(m!=null){val v=m.groupValues[2].toInt();value=if(m.groupValues[1]=="cp")v.coerceIn(-3000,3000) else if(v>0)3000-minOf(100,kotlin.math.abs(v))*5 else -3000+minOf(100,kotlin.math.abs(v))*5}
            }
            line.startsWith("bestmove ")
        }
        return value
    }
    /** Score several plausible candidate moves in a single bounded search. */
    @Synchronized fun candidates(fen:String,legal:List<Move>,nodes:Int,limit:Int=6,preferred:List<Move> = emptyList(),timeLimitMs:Int=800):Map<Move,Int>{
        if(legal.isEmpty())return emptyMap()
        require(!fen.contains('\n')&&!fen.contains('\r'))
        val byUci=legal.associateBy{moveKey(it)}
        val allowed=if(preferred.isEmpty())legal else preferred.filter{it in legal}.distinct()
        if(allowed.isEmpty())return emptyMap()
        val n=limit.coerceIn(1,allowed.size)
        send("setoption name MultiPV value "+n)
        send("position fen "+fen)
        val scores=mutableMapOf<Move,Pair<Int,Int>>()
        val suffix=if(preferred.isEmpty())"" else " searchmoves "+allowed.joinToString(" "){moveKey(it)}
        try{
            val limitMs=timeLimitMs.coerceIn(20,3000)
            send("go nodes "+nodes.coerceIn(200,30000)+" movetime "+limitMs+suffix)
            until(limitMs.toLong()+500){line->
                if(line.startsWith("info ")&&!line.contains("lowerbound")&&!line.contains("upperbound")){
                    val pv=Regex("""\bpv\s+([a-h][1-8][a-h][1-8][qrbn]?)""").find(line)?.groupValues?.get(1)
                    val m=pv?.let{byUci[it]}
                    val score=Regex("""\bscore (cp|mate) (-?\d+)""").find(line)
                    val depth=Regex("""\bdepth (\d+)""").find(line)?.groupValues?.get(1)?.toIntOrNull()?:0
                    if(m!=null&&score!=null&&depth>=(scores[m]?.first?:-1)){
                        val v=score.groupValues[2].toInt()
                        scores[m]=depth to if(score.groupValues[1]=="cp")v.coerceIn(-3000,3000) else if(v>=0)3000 else -3000
                    }
                }
                line.startsWith("bestmove ")
            }
        }catch(e:Exception){
            runCatching{send("stop");until(300){it.startsWith("bestmove ")}}.onFailure{process.destroyForcibly()}
            throw e
        }finally{if(process.isAlive)send("setoption name MultiPV value 1")}
        return scores.mapValues{it.value.second}
    }
    @Synchronized override fun close(){
        runCatching{send("quit")};runCatching{output.close()};process.destroy()
        if(!process.waitFor(500,TimeUnit.MILLISECONDS))process.destroyForcibly()
    }
    companion object{
        fun open(context:Context):Stockfish{
            val executable=File(context.applicationInfo.nativeLibraryDir,"libstockfish.so")
            require(executable.canExecute()){"Stockfish is not installed for this ABI"}
            val p=ProcessBuilder(executable.absolutePath).redirectErrorStream(true).start()
            val sf=Stockfish(p)
            return try{sf.init();sf}catch(e:Exception){sf.close();throw e}
        }
    }
}
