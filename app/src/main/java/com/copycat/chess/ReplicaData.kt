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
internal fun positionKey(fen:String)=fen.split(' ').take(3).joinToString(" ")
internal fun moveKey(m:Move)=m.from.name.lowercase()+m.to.name.lowercase()+
    (if(m.promotion==Piece.NONE) "" else when(m.promotion.kind()){"KNIGHT"->"n";"BISHOP"->"b";"ROOK"->"r";else->"q"})
internal data class ArchiveGame(val id:String,val pgn:String,val seconds:Int,val end:Long,val white:Boolean,val rating:Int,val opponentRating:Int=rating,val resultScore:Double?=null,val rated:Boolean=true)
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
    var latestRating=0
    var latestDate=0L
    val recentRatings=mutableListOf<Int>()
    val sharedBook=mutableMapOf<String,MutableMap<String,Double>>()
    val book=mutableMapOf<String,MutableMap<String,Double>>()
    val traits=mutableMapOf<String,Double>()
    val opportunities=mutableMapOf<String,Double>()
    val losses=mutableMapOf<String,MutableList<Int>>()
    val contextualLosses=mutableMapOf<String,MutableList<Int>>()
    val performanceGames=mutableListOf<Pair<Int,Double>>()
    val moveTimeByPosition=mutableMapOf<String,MutableList<Double>>()
    val openingPlans=mutableMapOf<String,Double>()
    val openingOffers=mutableMapOf<String,Double>()
    var tested=0
    var hits=0
    var baselineHits=0
    val times=mutableMapOf<String,MutableList<Double>>()
    val rating:Int? get()=if(recentRatings.isNotEmpty())recentRatings.sorted()[recentRatings.size/2] else if(latestRating>0)latestRating else if(ratingWeight>0)(ratingSum/ratingWeight).roundToInt() else null
    val performanceRating:Int? get()=estimatePerformance(performanceGames,rating)
    val conditioningRating:Int? get()=performanceRating?:rating
    val botRating:Int? get()=conditioningRating?.let{approximateBotRating(it)}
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
        val openingDurations=mutableListOf<Pair<String,Double>>()
        val offered=mutableListOf<String>()
        val planChoices=mutableListOf<String>()
        val planOffers=mutableListOf<String>()
        var prev:Double?=seconds.toDouble()
        val weight=2.0.pow(-((newest-game.end).coerceAtLeast(0)/86400.0)/21.0)
        for((i,m) in parsed.withIndex()){
            val legal=board.legalMoves()
            if(m !in legal)return false
            if((board.sideToMove==Side.WHITE)==game.white){
                val phase=phaseKey(board,i)
                offered.addAll(legal.map{trait(board,it,i,phase)}.distinct())
                if(i<24){
                    planChoices.add(openingPlanKey(m,i))
                    planOffers.addAll(legal.map{openingPlanKey(it,i)})
                }
                observations.add(Triple(if(i<60)positionKey(board.fen) else "",moveKey(m),trait(board,m,i,phase)))
                val left=tokens[i].clock
                val p=prev
                if(p!=null&&left!=null&&left<=p+.15&&left>=0){
                    val duration=(p-left).coerceAtLeast(.05)
                    durations.add(timeKey(p,i) to duration)
                    if(i<40)openingDurations.add(positionKey(board.fen) to duration)
                }
                prev=left
            }
            if(!board.doMove(m))return false
        }
        games++;plies+=observations.size
        if(game.rating>0){ratingSum+=game.rating*weight;ratingWeight+=weight;if(game.end>=latestDate){latestDate=game.end;latestRating=game.rating};if(recentRatings.size<15)recentRatings.add(game.rating)}
        if(game.rated&&game.opponentRating>0&&game.resultScore!=null&&performanceGames.size<60)performanceGames.add(game.opponentRating to game.resultScore)
        if(weight>=.25)for((key,d) in openingDurations){val v=moveTimeByPosition.getOrPut(key){mutableListOf()};if(v.size<40)v.add(d)}
        for((pos,m,t) in observations){
            if(pos.isNotEmpty()){val b=book.getOrPut(pos){mutableMapOf()};b[m]=(b[m]?:0.0)+weight}
            traits[t]=(traits[t]?:0.0)+weight
        }
        for(t in offered)opportunities[t]=(opportunities[t]?:0.0)+weight
        for(t in planChoices)openingPlans[t]=(openingPlans[t]?:0.0)+weight
        for(t in planOffers)openingOffers[t]=(openingOffers[t]?:0.0)+weight
        if(weight>=.25||games<=10)for((key,d) in durations){val l=times.getOrPut(key){mutableListOf()};if(l.size<1500)l.add(d)}
        return true
    }
    fun toJson():JSONObject=JSONObject().put("seconds",seconds).put("games",games).put("plies",plies)
        .put("ratingSum",ratingSum).put("ratingWeight",ratingWeight).put("latestRating",latestRating).put("latestDate",latestDate).put("recentRatings",JSONArray(recentRatings)).put("sharedBook",JSONObject(sharedBook.mapValues{JSONObject(it.value)}))
        .put("book",JSONObject(book.mapValues{JSONObject(it.value)})).put("traits",JSONObject(traits))
        .put("times",JSONObject(times.mapValues{JSONArray(it.value)}))
        .put("opportunities",JSONObject(opportunities)).put("losses",JSONObject(losses.mapValues{JSONArray(it.value)}))
        .put("tested",tested).put("hits",hits).put("baselineHits",baselineHits)
        .put("contextualLosses",JSONObject(contextualLosses.mapValues{JSONArray(it.value)}))
        .put("performanceGames",JSONArray(performanceGames.map{JSONArray(listOf(it.first,it.second))}))
        .put("moveTimeByPosition",JSONObject(moveTimeByPosition.mapValues{JSONArray(it.value)}))
        .put("openingPlans",JSONObject(openingPlans)).put("openingOffers",JSONObject(openingOffers))
    companion object{
        fun fromJson(j:JSONObject):StyleBucket{
            val b=StyleBucket(j.getInt("seconds"));b.games=j.optInt("games");b.plies=j.optInt("plies")
            b.ratingSum=j.optDouble("ratingSum",0.0);b.ratingWeight=j.optDouble("ratingWeight",0.0)
            b.latestRating=j.optInt("latestRating");b.latestDate=j.optLong("latestDate")
            j.optJSONArray("recentRatings")?.let{a->for(i in 0 until a.length())b.recentRatings.add(a.getInt(i))}
            j.optJSONObject("sharedBook")?.let{o->o.keys().forEach{k->val v=o.getJSONObject(k);b.sharedBook[k]=v.keys().asSequence().associateWith{v.getDouble(it)}.toMutableMap()}}
            j.optJSONObject("book")?.let{o->o.keys().forEach{k->val v=o.getJSONObject(k);b.book[k]=v.keys().asSequence().associateWith{v.getDouble(it)}.toMutableMap()}}
            j.optJSONObject("traits")?.let{o->o.keys().forEach{k->b.traits[k]=o.getDouble(k)}}
            j.optJSONObject("times")?.let{o->o.keys().forEach{k->val a=o.getJSONArray(k);b.times[k]=(0 until a.length()).map{a.getDouble(it)}.toMutableList()}}
            j.optJSONObject("opportunities")?.let{o->o.keys().forEach{k->b.opportunities[k]=o.getDouble(k)}}
            j.optJSONObject("losses")?.let{o->o.keys().forEach{k->val a=o.getJSONArray(k);b.losses[k]=(0 until a.length()).map{a.getInt(it)}.toMutableList()}}
            j.optJSONObject("contextualLosses")?.let{o->o.keys().forEach{k->val a=o.getJSONArray(k);b.contextualLosses[k]=(0 until a.length()).map{a.getInt(it)}.toMutableList()}}
            j.optJSONArray("performanceGames")?.let{a->for(i in 0 until a.length()){val row=a.getJSONArray(i);b.performanceGames.add(row.getInt(0) to row.getDouble(1))}}
            j.optJSONObject("moveTimeByPosition")?.let{o->o.keys().forEach{k->val a=o.getJSONArray(k);b.moveTimeByPosition[k]=(0 until a.length()).map{a.getDouble(it)}.toMutableList()}}
            j.optJSONObject("openingPlans")?.let{o->o.keys().forEach{k->b.openingPlans[k]=o.getDouble(k)}}
            j.optJSONObject("openingOffers")?.let{o->o.keys().forEach{k->b.openingOffers[k]=o.getDouble(k)}}
            b.tested=j.optInt("tested");b.hits=j.optInt("hits");b.baselineHits=j.optInt("baselineHits")
            return b
        }
    }
}
internal data class ReplicaStyle(val name:String,val buckets:Map<Int,StyleBucket>,val avatar:String="",val updated:Long=System.currentTimeMillis(),val schema:Int=1,val deep:Boolean=false){
    val count get()=buckets.values.sumOf{it.games}
    fun json()=JSONObject().put("name",name).put("avatar",avatar).put("updated",updated).put("schema",schema).put("deep",deep)
        .put("buckets",JSONArray(buckets.values.map{it.toJson()}))
    companion object{
        fun read(context:Context,name:String):ReplicaStyle?=runCatching{
            val j=JSONObject(file(context,name).readText())
            val a=j.getJSONArray("buckets")
            ReplicaStyle(j.getString("name"),(0 until a.length()).map{StyleBucket.fromJson(a.getJSONObject(it))}.associateBy{it.seconds},j.optString("avatar"),j.optLong("updated"),j.optInt("schema",1),j.optBoolean("deep",false))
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
    val key=positionKey(board.fen)
    val direct=book[key].orEmpty()
    val known=if(direct.isNotEmpty())direct else sharedBook[key].orEmpty()
    val counts=legal.associateWith{known[moveKey(it)]?:0.0}
    val count=counts.values.sum()
    // Shrink sparse opening statistics towards Maia rather than memorizing one game.
    val blend=if(count>0)(count/(count+.35)).coerceAtMost(if(direct.isNotEmpty()) .995 else .90) else 0.0
    return legal.associateWith{m->(1-blend)*weighted.getValue(m)/total+
        if(count>0)blend*counts.getValue(m)/count else 0.0}
}
internal fun StyleBucket.delayMs(remaining:Long,ply:Int,fen:String?=null):Long{
    val key=timeKey(remaining/1000.0,ply)
    val samples=times[key].orEmpty()
    val nearby=times.filterKeys{it.substringBefore(':')==key.substringBefore(':')}.values.flatten()
    val exact=fen?.let{moveTimeByPosition[positionKey(it)]}.orEmpty()
    val pool=if(exact.size>=4&&remaining>seconds*250L)exact else if(samples.size>=4)samples else if(nearby.size>=4)nearby else emptyList()
    val sorted=pool.sorted()
    val estimate=if(sorted.isNotEmpty())sorted[(Random.nextDouble(.05,.90)*(sorted.size-1)).roundToInt()]
        else if(ply<12) min(seconds/100.0,remaining/1000.0/24) else min(seconds/45.0,remaining/1000.0/18)
    return (estimate*1000).toLong().coerceIn(100,max(100L,(remaining*.35).toLong()))
}

internal fun openingPlanKey(m:Move,ply:Int)= "${ply%2}:${ply/8}:${moveKey(m)}"
internal fun StyleBucket.styleWeights(board:Board,legal:List<Move>,ply:Int,base:Map<Move,Double>?=null):Map<Move,Double>{
    val phase=phaseKey(board,ply)
    val sample=losses[phase].orEmpty()
    val temperature=if(sample.size>=12)(.65+sample.sorted()[sample.size/2]/350.0).coerceIn(.65,1.05) else .8
    return legal.associateWith{m->
        val key=trait(board,m,ply,phase)
        val observed=traits[key]?:0.0
        val offered=opportunities[key]?:0.0
        val adjustment=if(offered>0)((observed+2)/(offered+8)*4).coerceIn(.3,2.5).pow(.65) else 1.0
        val plan=if(ply<24){
            val k=openingPlanKey(m,ply)
            val observedPlan=openingPlans[k]?:0.0
            val offeredPlan=openingOffers[k]?:0.0
            if(offeredPlan>=3)((observedPlan+1)/(offeredPlan+5)*8).coerceIn(.55,4.0) else 1.0
        }else 1.0
        (base?.get(m)?.coerceAtLeast(1e-12)?.pow(1.0/temperature)?:if(base==null)1.0 else 1e-9)*adjustment*plan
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
            val base=engine.policy(history.takeLast(8),legal,conditioningRating?:800,game.opponentRating.takeIf{it>0}?:800)
            val adjusted=personalPolicy(board,legal,ply,base)
            val predicted=adjusted.maxByOrNull{it.value}?.key
            tested++;if(predicted==actual)hits++
            if(base.maxByOrNull{it.value}?.key==actual)baselineHits++
        }
        if(!board.doMove(actual))return
        history.add(board.fen)
    }
}
internal fun pressureBand(remaining:Double,seconds:Int)=when{
    remaining<=5.0->"critical"
    remaining<=seconds*.20->"low"
    else->"normal"
}
internal fun advantageBand(best:Int)=when{
    best>=250->"winning"
    best<=-250->"losing"
    else->"balanced"
}
internal fun skillContext(phase:String,remaining:Double,seconds:Int,best:Int)=
    phase+":"+pressureBand(remaining,seconds)+":"+advantageBand(best)

// Regularized performance rating from actual rated game results, not a bot Elo test.
// Local display heuristic, NOT an official Chess.com conversion or an engine setting.
internal fun approximateBotRating(human:Int):Int {
    val offset=(700.0*(1.0-(human-400).coerceIn(0,2400)/2400.0))
    return (((human+offset)/50).roundToInt()*50).coerceIn(100,3200)
}
internal fun estimatePerformance(games:List<Pair<Int,Double>>,anchor:Int?):Int?{
    val valid=games.filter{it.first in 100..3500&&it.second in 0.0..1.0}
    if(valid.size<12)return null
    val center=anchor?:valid.map{it.first}.sorted()[valid.size/2]
    var low=100.0;var high=3200.0
    repeat(30){
        val mid=(low+high)/2
        var residual=0.0
        for((opp,score) in valid)residual+=score-1/(1+10.0.pow((opp-mid)/400))
        // Eight pseudo-games anchor a small sample near recent public rating.
        residual+=8*(.5-1/(1+10.0.pow((center-mid)/400)))
        if(residual>0)low=mid else high=mid
    }
    return (((low+high)/2)/10).roundToInt()*10
}
internal fun StyleBucket.observeLosses(game:ArchiveGame,sf:Stockfish,limit:Int,deep:Boolean=false){
    val moves=parsedGame(game)?:return
    val clocks=mainLine(game.pgn)
    val board=Board()
    var remaining=seconds.toDouble()
    // Interleave positions across phases instead of exhausting the budget in the opening.
    var sampled=0
    for((ply,m) in moves.withIndex()){
        val legal=board.legalMoves()
        if(m !in legal)return
        if((board.sideToMove==Side.WHITE)==game.white){
            val phase=phaseKey(board,ply)
            val rare=phase.startsWith("mate_")||phase=="pawn_end"
            val stride=if(deep)2 else 6
            if(legal.size>1&&(rare||ply%stride==(if(game.white)0 else 1))&&sampled<(if(deep)70 else 24)&&losses.values.sumOf{it.size}<limit){
                val scores=sf.candidates(board.fen,legal,if(deep)14000 else 5500,if(deep)6 else 4,timeLimitMs=if(deep)1400 else 800)
                val best=scores.values.maxOrNull()
                val played=scores[m]?:sf.evaluate(board.fen,if(deep)14000 else 5500,moveKey(m))
                if(best!=null&&played!=null){
                    val loss=(best-played).coerceIn(0,3000)
                    losses.getOrPut(phase){mutableListOf()}.add(loss)
                    contextualLosses.getOrPut(skillContext(phase,remaining,seconds,best)){mutableListOf()}.add(loss)
                    sampled++
                }
            }
            remaining=clocks.getOrNull(ply)?.clock?:remaining
        }
        if(!board.doMove(m))return
    }
}

internal fun mergeOpeningEvidence(buckets:Collection<StyleBucket>){
    for(b in buckets){
        b.sharedBook.clear()
        for(other in buckets){
            if(other===b)continue
            for((key,moves) in other.book){
                if(b.book.containsKey(key))continue
                val target=b.sharedBook.getOrPut(key){mutableMapOf()}
                for((move,n) in moves)target[move]=(target[move]?:0.0)+n*.5
            }
        }
    }
}
