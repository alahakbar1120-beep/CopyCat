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
internal data class ArchiveGame(val id:String,val pgn:String,val seconds:Int,val end:Long,val white:Boolean,val rating:Int)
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
internal fun trait(board:Board,m:Move,ply:Int):String{
    val piece=board.getPiece(m.from)
    val capture=board.getPiece(m.to)!=Piece.NONE || piece.kind()=="PAWN"&&file(m.from)!=file(m.to)
    val phase=if(ply<16)"open" else if(ply<60)"mid" else "late"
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
        var prev:Double?=seconds.toDouble()
        val weight=2.0.pow(-((newest-game.end).coerceAtLeast(0)/86400.0)/30.0)
        for((i,m) in parsed.withIndex()){
            if(m !in board.legalMoves())return false
            if((board.sideToMove==Side.WHITE)==game.white){
                observations.add(Triple(if(i<40)positionKey(board.fen) else "",moveKey(m),trait(board,m,i)))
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
        if(weight>=.125)for((key,d) in durations){val l=times.getOrPut(key){mutableListOf()};if(l.size<1500)l.add(d)}
        return true
    }
    fun toJson():JSONObject=JSONObject().put("seconds",seconds).put("games",games).put("plies",plies)
        .put("ratingSum",ratingSum).put("ratingWeight",ratingWeight)
        .put("book",JSONObject(book.mapValues{JSONObject(it.value)})).put("traits",JSONObject(traits))
        .put("times",JSONObject(times.mapValues{JSONArray(it.value)}))
    companion object{
        fun fromJson(j:JSONObject):StyleBucket{
            val b=StyleBucket(j.getInt("seconds"));b.games=j.optInt("games");b.plies=j.optInt("plies")
            b.ratingSum=j.optDouble("ratingSum",0.0);b.ratingWeight=j.optDouble("ratingWeight",0.0)
            j.optJSONObject("book")?.let{o->o.keys().forEach{k->val v=o.getJSONObject(k);b.book[k]=v.keys().asSequence().associateWith{v.getDouble(it)}.toMutableMap()}}
            j.optJSONObject("traits")?.let{o->o.keys().forEach{k->b.traits[k]=o.getDouble(k)}}
            j.optJSONObject("times")?.let{o->o.keys().forEach{k->val a=o.getJSONArray(k);b.times[k]=(0 until a.length()).map{a.getDouble(it)}.toMutableList()}}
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
    if(weights.isEmpty())return null
    var point=Random.nextDouble()*weights.values.sum()
    for((m,w) in weights){point-=w;if(point<=0)return m}
    return weights.keys.last()
}
internal fun StyleBucket.choose(board:Board,legal:List<Move>,ply:Int,base:Map<Move,Double>?=null):Move?{
    val openings=book[positionKey(board.fen)]
    if(openings!=null){
        val known=legal.mapNotNull{m->openings[moveKey(m)]?.let{m to it}}.toMap()
        if(known.isNotEmpty()&&Random.nextDouble()<(.55+.4*(known.values.sum()/4).coerceIn(0.0,1.0)))return weightedMove(known)
    }
    val weights=legal.associateWith{m->
        val frequency=(traits[trait(board,m,ply)]?:0.0)+1.0
        (base?.get(m)?:if(base==null)1.0 else 1e-9)*frequency.pow(.45)
    }
    return weightedMove(weights)
}
internal fun StyleBucket.delayMs(remaining:Long,ply:Int):Long{
    val samples=times[timeKey(remaining/1000.0,ply)].orEmpty()
    val estimate=if(samples.isNotEmpty())samples.random() else if(times.isNotEmpty())times.values.flatten().random() else seconds/40.0
    return (estimate*1000).toLong().coerceAtLeast(100)
}
