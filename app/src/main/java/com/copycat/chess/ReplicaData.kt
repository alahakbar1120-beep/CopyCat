package com.copycat.chess

import android.content.Context
import android.util.AtomicFile
import androidx.work.*
import com.github.bhlangonijr.chesslib.*
import com.github.bhlangonijr.chesslib.move.Move
import com.github.bhlangonijr.chesslib.move.MoveList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.ensureActive
import org.json.JSONObject
import org.json.JSONArray
import java.io.File
import java.io.IOException
import java.net.URL
import java.net.HttpURLConnection
import java.util.Locale
import kotlin.math.*
import kotlin.random.Random

internal val supportedControls=setOf(60,180,300,600)
internal fun controlSeconds(raw:String):Int? {
    val p=raw.split("+")
    if(p.size>2 || (p.size==2 && p[1]!="0"))return null
    return p[0].toIntOrNull()?.takeIf{it in supportedControls}
}
internal fun profileKey(name:String)=name.lowercase(Locale.ROOT)
internal fun positionKey(fen:String)=fen.split(' ').take(4).joinToString(" ")
internal fun moveKey(m:Move)=m.from.name.lowercase()+m.to.name.lowercase()+
    (if(m.promotion==Piece.NONE) "" else when(m.promotion.kind()){"KNIGHT"->"n";"BISHOP"->"b";"ROOK"->"r";else->"q"})
internal data class ArchiveGame(val id:String,val pgn:String,val seconds:Int,val end:Long,val white:Boolean,val rating:Int,val opponentRating:Int=rating)
internal data class Ply(val san:String,var clock:Double?=null)
internal fun clockSeconds(s:String):Double?{
    val p=s.split(':').map{it.toDoubleOrNull()?:return null}
    if(p.size !in 2..3 || p.any{!it.isFinite()||it<0})return null
    return p.fold(0.0){a,b->a*60+b}
}
internal fun mainLine(pgn:String):List<Ply>{
    val body=pgn.lineSequence().filterNot{it.trimStart().startsWith("[")}.joinToString("\n")
    val tokens=Regex("""\{[^}]*\}|;[^\n]*|[()]|[^\s{}();]+""").findAll(body)
    val out=mutableListOf<Ply>();var depth=0
    for(m in tokens){
        val t=m.value
        when{
            t=="("->depth++
            t==")"->depth=(depth-1).coerceAtLeast(0)
            depth>0->Unit
            t.startsWith("{")->Regex("""\[%clk\s+([0-9:.]+)\]""").find(t)?.groupValues?.get(1)?.let{v->out.lastOrNull()?.clock=clockSeconds(v)}
            t.startsWith(";")||t.startsWith("$")->Unit
            else->{
                val san=t.replace(Regex("""^\d+\.+"""),"").trimEnd('!','?')
                if(san.isNotEmpty()&&san !in setOf("1-0","0-1","1/2-1/2","*","..."))out.add(Ply(san))
            }
        }
    }
    return out
}
internal fun phaseKey(board:Board,ply:Int):String{
    val pieces=squares.map{board.getPiece(it)}.filter{it!=Piece.NONE&&it.kind()!="KING"}
    if(pieces.size==1&&pieces[0].kind() in setOf("QUEEN","ROOK"))return "mate_"+pieces[0].kind()
    if(pieces.isNotEmpty()&&pieces.all{it.kind()=="PAWN"})return "pawn_end"
    if(pieces.size<=8)return "late"
    return if(ply<16)"open" else "mid"
}
internal fun trait(board:Board,m:Move,ply:Int,phase:String=phaseKey(board,ply)):String{
    val piece=board.getPiece(m.from)
    val capture=board.getPiece(m.to)!=Piece.NONE || piece.kind()=="PAWN"&&file(m.from)!=file(m.to)
    val action=if(piece.kind()=="KING"&&abs(file(m.from)-file(m.to))==2)"castle" else if(capture)"capture" else "quiet"
    return phase+":"+piece.kind()+":"+action
}
internal class StyleBucket(val seconds:Int){
    var games=0
    var plies=0
    var ratingSum=0.0
    var ratingWeight=0.0
    val book=mutableMapOf<String,MutableMap<String,Double>>()
    val traits=mutableMapOf<String,Double>()
    val opportunities=mutableMapOf<String,Double>()
    val losses=mutableMapOf<String,MutableList<Int>>()
    var tested=0
    var hits=0
    var baselineHits=0
    val times=mutableMapOf<String,MutableList<Double>>()
    val rating:Int? get()=if(ratingWeight>0)(ratingSum/ratingWeight).roundToInt() else null
    fun timeKey(remaining:Double,ply:Int):String {
        val part=when{remaining<5->0;remaining<15->1;remaining<seconds*.25->2;else->3}
        return "$part:"+(if(ply<16)0 else if(ply<60)1 else 2)
    }
    fun observe(game:ArchiveGame,newest:Long):Boolean{
        val tokens=mainLine(game.pgn)
        if(tokens.isEmpty()||tokens.size>1000)return false
        val list=MoveList()
        val parsed=runCatching{list.loadFromSan(tokens.joinToString(" "){it.san});list.toList()}.getOrNull()?:return false
        if(parsed.size!=tokens.size)return false
        val board=Board()
        val observations=mutableListOf<Triple<String,String,String>>()
        val durations=mutableListOf<Pair<String,Double>>()
        val offered=mutableListOf<String>()
        var prev:Double?=seconds.toDouble()
        val weight=2.0.pow(-((newest-game.end).coerceAtLeast(0)/86400.0)/30.0)
        for((i,m) in parsed.withIndex()){
            val legal=board.legalMoves()
            if(m !in legal)return false
            if((board.sideToMove==Side.WHITE)==game.white){
                val phase=phaseKey(board,i)
                offered.addAll(legal.map{trait(board,it,i,phase)}.distinct())
                observations.add(Triple(if(i<40)positionKey(board.fen) else "",moveKey(m),trait(board,m,i,phase)))
                val left=tokens[i].clock
                val p=prev
                if(p!=null&&left!=null&&left<=p+.15&&left>=0)durations.add(timeKey(p,i) to (p-left).coerceAtLeast(.05))
                prev=left
            }
            if(!board.doMove(m))return false
        }
        games++;plies+=observations.size
        if(game.rating>0){ratingSum+=game.rating*weight;ratingWeight+=weight}
        for((pos,m,t) in observations){
            if(pos.isNotEmpty()){val b=book.getOrPut(pos){mutableMapOf()};b[m]=(b[m]?:0.0)+weight}
            traits[t]=(traits[t]?:0.0)+weight
        }
        for(t in offered)opportunities[t]=(opportunities[t]?:0.0)+weight
        if(weight>=.125)for((key,d) in durations){val l=times.getOrPut(key){mutableListOf()};if(l.size<1500)l.add(d)}
        return true
    }
    fun toJson():JSONObject=JSONObject().put("seconds",seconds).put("games",games).put("plies",plies)
        .put("ratingSum",ratingSum).put("ratingWeight",ratingWeight)
        .put("book",JSONObject(book.mapValues{JSONObject(it.value)})).put("traits",JSONObject(traits))
        .put("times",JSONObject(times.mapValues{JSONArray(it.value)}))
        .put("opportunities",JSONObject(opportunities)).put("losses",JSONObject(losses.mapValues{JSONArray(it.value)}))
        .put("tested",tested).put("hits",hits).put("baselineHits",baselineHits)
    companion object{
        fun fromJson(j:JSONObject):StyleBucket{
            val b=StyleBucket(j.getInt("seconds"));b.games=j.optInt("games");b.plies=j.optInt("plies")
            b.ratingSum=j.optDouble("ratingSum",0.0);b.ratingWeight=j.optDouble("ratingWeight",0.0)
            j.optJSONObject("book")?.let{o->o.keys().forEach{k->val v=o.getJSONObject(k);b.book[k]=v.keys().asSequence().associateWith{v.getDouble(it)}.toMutableMap()}}
            j.optJSONObject("traits")?.let{o->o.keys().forEach{k->b.traits[k]=o.getDouble(k)}}
            j.optJSONObject("times")?.let{o->o.keys().forEach{k->val a=o.getJSONArray(k);b.times[k]=(0 until a.length()).map{a.getDouble(it)}.toMutableList()}}
            j.optJSONObject("opportunities")?.let{o->o.keys().forEach{k->b.opportunities[k]=o.getDouble(k)}}
            j.optJSONObject("losses")?.let{o->o.keys().forEach{k->val a=o.getJSONArray(k);b.losses[k]=(0 until a.length()).map{a.getInt(it)}.toMutableList()}}
            b.tested=j.optInt("tested");b.hits=j.optInt("hits");b.baselineHits=j.optInt("baselineHits")
            return b
        }
    }
}
internal data class ReplicaStyle(val name:String,val buckets:Map<Int,StyleBucket>,val avatar:String="",val updated:Long=System.currentTimeMillis()){
    val count get()=buckets.values.sumOf{it.games}
    fun json()=JSONObject().put("name",name).put("avatar",avatar).put("updated",updated)
        .put("buckets",JSONArray(buckets.values.map{it.toJson()}))
    companion object{
        fun read(context:Context,name:String):ReplicaStyle?=runCatching{
            val j=JSONObject(file(context,name).readText())
            val a=j.getJSONArray("buckets")
            ReplicaStyle(j.getString("name"),(0 until a.length()).map{StyleBucket.fromJson(a.getJSONObject(it))}.associateBy{it.seconds},j.optString("avatar"),j.optLong("updated"))
        }.getOrNull()
        fun file(context:Context,name:String)=File(context.filesDir,"style_"+profileKey(name)+".json")
        fun save(context:Context,style:ReplicaStyle){
            val atomic=AtomicFile(file(context,style.name));val out=atomic.startWrite()
            try{out.write(style.json().toString().toByteArray());atomic.finishWrite(out)}catch(e:Exception){atomic.failWrite(out);throw e}
        }
    }
}
internal fun weightedMove(weights:Map<Move,Double>):Move?{
    val valid=weights.filterValues{it.isFinite()&&it>0.0}
    if(valid.isEmpty())return null
    var point=Random.nextDouble()*valid.values.sum()
    for((m,w) in valid){point-=w;if(point<=0)return m}
    return valid.keys.last()
}
internal fun StyleBucket.choose(board:Board,legal:List<Move>,ply:Int,base:Map<Move,Double>?=null):Move? =
    weightedMove(personalPolicy(board,legal,ply,base))

internal fun StyleBucket.personalPolicy(board:Board,legal:List<Move>,ply:Int,base:Map<Move,Double>?=null):Map<Move,Double>{
    val weighted=styleWeights(board,legal,ply,base)
    val total=weighted.values.sum()
    if(total<=0||!total.isFinite())return emptyMap()
    val known=book[positionKey(board.fen)].orEmpty()
    val counts=legal.associateWith{known[moveKey(it)]?:0.0}
    val count=counts.values.sum()
    // Shrink sparse opening statistics towards Maia rather than memorizing one game.
    val blend=if(count>0)(count/(count+2.5)).coerceAtMost(.95) else 0.0
    return legal.associateWith{m->(1-blend)*weighted.getValue(m)/total+
        if(count>0)blend*counts.getValue(m)/count else 0.0}
}
internal fun StyleBucket.delayMs(remaining:Long,ply:Int):Long{
    val samples=times[timeKey(remaining/1000.0,ply)].orEmpty()
    val nearby=times.filterKeys{it.substringBefore(':')==timeKey(remaining/1000.0,ply).substringBefore(':')}.values.flatten()
    val pool=if(samples.size>=5)samples else if(nearby.isNotEmpty())nearby else times.values.flatten()
    val estimate=if(pool.isNotEmpty())pool.random() else seconds/40.0
    // Sparse data falls back to clock-aware timing; recorded delays may still flag.
    val adjusted=if(samples.isNotEmpty()||nearby.isNotEmpty())estimate else min(estimate,max(.10,remaining/1000.0/18))
    return (adjusted*1000).toLong().coerceAtLeast(100)
}

internal fun StyleBucket.styleWeights(board:Board,legal:List<Move>,ply:Int,base:Map<Move,Double>?=null):Map<Move,Double>{
    val phase=phaseKey(board,ply)
    val sample=losses[phase].orEmpty()
    val temperature=if(sample.size>=12)(.9+sample.average()/500.0).coerceIn(.9,1.5) else 1.0
    return legal.associateWith{m->
        val key=trait(board,m,ply,phase)
        val observed=traits[key]?:0.0
        val offered=opportunities[key]?:0.0
        val adjustment=if(offered>0)((observed+2)/(offered+8)*4).coerceIn(.3,2.5).pow(.65) else 1.0
        (base?.get(m)?.coerceAtLeast(1e-12)?.pow(1.0/temperature)?:if(base==null)1.0 else 1e-9)*adjustment
    }
}
internal fun parsedGame(game:ArchiveGame):List<Move>?=runCatching{
    val tokens=mainLine(game.pgn)
    if(tokens.isEmpty()||tokens.size>1000)return null
    MoveList().apply{loadFromSan(tokens.joinToString(" "){it.san})}.toList().takeIf{it.size==tokens.size}
}.getOrNull()
internal fun StyleBucket.validate(game:ArchiveGame,engine:MaiaEngine?){
    val moves=parsedGame(game)?:return
    val board=Board()
    val history=mutableListOf(board.fen)
    for((ply,actual) in moves.withIndex()){
        val legal=board.legalMoves()
        if(actual !in legal)return
        if(engine!=null&&(board.sideToMove==Side.WHITE)==game.white&&ply%4<2&&tested<240){
            val base=engine.policy(history.takeLast(8),legal,rating?:800,game.opponentRating.takeIf{it>0}?:800)
            val adjusted=personalPolicy(board,legal,ply,base)
            val predicted=adjusted.maxByOrNull{it.value}?.key
            tested++;if(predicted==actual)hits++
            if(base.maxByOrNull{it.value}?.key==actual)baselineHits++
        }
        if(!board.doMove(actual))return
        history.add(board.fen)
    }
}
internal fun StyleBucket.observeLosses(game:ArchiveGame,sf:Stockfish,limit:Int){
    val moves=parsedGame(game)?:return
    val board=Board()
    for((ply,m) in moves.withIndex()){
        val legal=board.legalMoves()
        if(m !in legal)return
        if((board.sideToMove==Side.WHITE)==game.white&&legal.size>1&&ply%6==(if(game.white)0 else 1)&&losses.values.sumOf{it.size}<limit){
            val best=sf.evaluate(board.fen,1200)
            val played=sf.evaluate(board.fen,1200,moveKey(m))
            if(best!=null&&played!=null)losses.getOrPut(phaseKey(board,ply)){mutableListOf()}.add((best-played).coerceIn(0,3000))
        }
        if(!board.doMove(m))return
    }
}
