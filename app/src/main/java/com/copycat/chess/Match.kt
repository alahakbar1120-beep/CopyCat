package com.copycat.chess

import android.os.SystemClock
import androidx.compose.runtime.*
import com.github.bhlangonijr.chesslib.*
import com.github.bhlangonijr.chesslib.move.Move
import com.github.bhlangonijr.chesslib.move.MoveList
import kotlin.math.abs
import kotlin.random.Random

internal data class Planned(val from: Square,val to: Square,val promotion: Piece=Piece.NONE)
internal data class Motion(val from: Square,val to: Square,val piece: Piece)
internal data class Played(val moves: List<Motion>,val sound: String,val dragged: Boolean,val serial: Int)
internal val squares=Square.values().filter { it!=Square.NONE }
internal fun file(s:Square)=s.ordinal%8
internal fun rank(s:Square)=s.ordinal/8
internal fun square(f:Int,r:Int)=Square.values()[r*8+f]
internal fun Piece.belongs(side:Side)=this!=Piece.NONE && name.startsWith(side.name+"_")
internal fun Piece.kind()=name.substringAfter('_')
internal fun opposite(side:Side)=if(side==Side.WHITE)Side.BLACK else Side.WHITE
internal fun promotionPieces(side:Side)=listOf("QUEEN","ROOK","BISHOP","KNIGHT").map{Piece.valueOf(side.name+"_"+it)}
internal fun potential(piece:Piece,from:Square,to:Square):Boolean {
    if(piece==Piece.NONE || from==to)return false
    val x=abs(file(to)-file(from));val dy=rank(to)-rank(from);val y=abs(dy)
    return when(piece.kind()){
        "PAWN" -> {val d=if(piece.belongs(Side.WHITE))1 else -1; dy==d && x<=1 || x==0 && dy==2*d && rank(from)==if(d==1)1 else 6}
        "KNIGHT" -> x*y==2
        "BISHOP" -> x==y
        "ROOK" -> x==0||y==0
        "QUEEN" -> x==0||y==0||x==y
        "KING" -> x<=1&&y<=1 || x==2&&y==0
        else -> false
    }
}

internal class Match(val seconds:Int,val human:Side,val whiteName:String,val blackName:String,
                     val whiteElo:Int?,val blackElo:Int?, private val now:()->Long={SystemClock.elapsedRealtime()}) {
    private val board=Board()
    private val history=mutableListOf(board.fen)
    fun engineHistory():List<String> = history.takeLast(8)
    private val moves=MoveList()
    private val moveClocks=mutableListOf<Long>()
    private var botPlan:Pair<Int,Move>?=null
    private fun material(p:Piece)=when(p.kind()){ "PAWN"->1;"KNIGHT","BISHOP"->3;"ROOK"->5;"QUEEN"->9;else->0 }
    private val clocks=mutableMapOf(Side.WHITE to seconds*1000L,Side.BLACK to seconds*1000L)
    private var started=now()
    var revision by mutableIntStateOf(0);private set
    var turn by mutableStateOf(Side.WHITE);private set
    var position by mutableStateOf(snapshot());private set
    var legal by mutableStateOf(board.legalMoves().toList());private set
    var selected by mutableStateOf<Square?>(null);private set
    var queued by mutableStateOf<List<Planned>>(emptyList());private set
    var promotion by mutableStateOf<Planned?>(null);private set
    var last by mutableStateOf<Played?>(null);private set
    var checkSquare by mutableStateOf<Square?>(null);private set
    var result by mutableStateOf("*");private set
    var reason by mutableStateOf("");private set
    val finished get()=result!="*"
    val myTurn get()=turn==human
    private fun snapshot()=squares.associateWith{board.getPiece(it)}
    fun time(side:Side,at:Long=now()):Long=(clocks.getValue(side)-if(!finished&&turn==side)(at-started).coerceAtLeast(0) else 0L).coerceAtLeast(0)
    fun tick() {
        if(!finished && time(turn)==0L) {
            clocks[turn]=0
            // A bare king cannot mate, unless opposing material can enable a legal mate (minor pieces).
            val winner=opposite(turn)
            val bare=position.values.none{it.belongs(winner)&&it.kind()!="KING"}
            end(if(bare)"1/2-1/2" else score(winner),"Time out")
        }
    }
    private fun score(winner:Side)=if(winner==Side.WHITE)"1-0" else "0-1"
    private fun end(value:String,why:String) {
        if(finished)return
        clocks[turn]=time(turn)
        result=value;reason=why;selected=null;queued=emptyList();promotion=null
    }
    fun resign(){end(score(opposite(human)),"Resignation")}
    fun projected():Map<Square,Piece> {
        val p=position.toMutableMap()
        for(m in queued){
            val piece=p[m.from]?:Piece.NONE
            p[m.from]=Piece.NONE
            if(piece.kind()=="KING"&&abs(file(m.from)-file(m.to))==2){
                val r=rank(m.from);val right=file(m.to)>file(m.from)
                val rf=square(if(right)7 else 0,r);val rt=square(if(right)5 else 3,r)
                p[rt]=p[rf]?:Piece.NONE;p[rf]=Piece.NONE
            }
            p[m.to]=if(m.promotion!=Piece.NONE)m.promotion else piece
        }
        return p
    }
    fun selectable(s:Square)=!finished&&promotion==null&&(if(myTurn)position else projected())[s]?.belongs(human)==true
    fun choose(s:Square){if(selectable(s))selected=s}
    fun clear(){selected=null;queued=emptyList();promotion=null}
    fun targets():Set<Square> {
        val from=selected?:return emptySet()
        if(myTurn)return legal.filter{it.from==from}.map{it.to}.toSet()
        val p=projected()[from]?:Piece.NONE
        return squares.filter{potential(p,from,it)}.toSet()
    }
    fun tap(s:Square) {
        if(finished||promotion!=null)return
        val f=selected
        when {
            f==s -> clear()
            f!=null && s in targets() -> request(f,s,false)
            selectable(s) -> choose(s)
            else -> clear()
        }
    }
    fun request(from:Square,to:Square,dragged:Boolean) {
        if(finished||promotion!=null)return
        val p=(if(myTurn)position else projected())[from]?:Piece.NONE
        if(!p.belongs(human)){clear();return}
        val candidates=legal.filter{it.from==from&&it.to==to}
        if(myTurn && candidates.isEmpty() || !myTurn && !potential(p,from,to)){clear();return}
        if(p.kind()=="PAWN" && rank(to) in listOf(0,7)){
            promotion=Planned(from,to);selected=null;return
        }
        submit(Planned(from,to),dragged)
    }
    fun promote(piece:Piece){val m=promotion?:return;promotion=null;submit(m.copy(promotion=piece),false)}
    fun cancelPromotion(){promotion=null;selected=null}
    private fun submit(m:Planned,dragged:Boolean) {
        selected=null
        if(myTurn){
            queued=emptyList()
            legal.find{it.from==m.from&&it.to==m.to&&it.promotion==m.promotion}?.let{play(it,dragged)}
        }else if(queued.size<12){queued=queued+m}
    }
    // Prepared on the human turn, from a hypothetical reply; never sees the actual next move.
    fun prepareBotPremove(expected:Int,style:StyleBucket?){
        if(finished||!myTurn||revision!=expected||style==null||style.games==0)return
        botPlan=null
        val remaining=time(opposite(human))
        val quick=style.times.values.flatten().let{v->if(v.size>=10)v.count{it<=.15}.toDouble()/v.size else 0.0}
        if(remaining>5000&&Random.nextDouble()>quick.coerceAtMost(.35))return
        val captures=legal.filter{board.getPiece(it.to).belongs(opposite(human))}
        val predicted=if(captures.isNotEmpty())captures.maxByOrNull{material(board.getPiece(it.to))} else if(remaining<=5000)legal.randomOrNull() else null
        if(predicted==null)return
        val simulated=Board().apply{loadFromFen(board.fen)}
        if(!simulated.doMove(predicted))return
        val replies=simulated.legalMoves()
        val recaptures=replies.filter{it.to==predicted.to&&simulated.getPiece(it.to).belongs(human)}
        val planned=if(recaptures.isNotEmpty())recaptures.minByOrNull{material(simulated.getPiece(it.from))}
            else null
        if(planned!=null)botPlan=expected+1 to planned
    }
    fun executeBotPremove(expected:Int):Boolean{
        val plan=botPlan;botPlan=null
        if(finished||myTurn||revision!=expected||plan?.first!=expected)return false
        val move=legal.find{it==plan.second}?:return false
        // Do not execute a speculative recapture if the opponent did not leave a capture.
        if(!board.getPiece(move.to).belongs(human))return false
        if(!chargePremove())return true
        play(move,false)
        return true
    }
    fun applyBotMove(expected:Int,move:Move?){
        if(finished||myTurn||revision!=expected)return
        if(move!=null&&move in legal)play(move,false)
    }
    fun botDelay(style:StyleBucket?):Long=style?.delayMs(time(turn),moves.size,board.fen) ?: when(seconds){60->400L;180->850L;300->1200L;else->1800L}
    fun botMove(expectedRevision:Int,style:StyleBucket?=null,policy:Map<Move,Double>?=null){
        if(finished||myTurn||revision!=expectedRevision)return
        if(style!=null&&style.games>0){style.choose(board,legal,moves.size,policy)?.let{play(it,false);return}}
        if(policy!=null){weightedMove(policy.filterKeys{it in legal})?.let{play(it,false);return}}
        // Temporary legal-move opponent.
        val captures=legal.filter{position[it.to]!=Piece.NONE}
        val pool=if(captures.isNotEmpty()&&Random.nextFloat()<.6f)captures else legal
        pool.randomOrNull()?.let{play(it,false)}
    }
    fun executePremove(){
        if(finished||!myTurn||queued.isEmpty())return
        val next=queued.first()
        val move=legal.find{it.from==next.from&&it.to==next.to&&it.promotion==next.promotion}
        if(move==null){clear();return}
        queued=queued.drop(1)
        // Minimum premove charge; clock is monotonic and independent of animation.
        if(!chargePremove())return
        play(move,false)
    }
    private fun chargePremove():Boolean {
        // Charge at least 100 ms in total, rather than charging both 100 ms and the full elapsed time.
        val elapsed=(now()-started).coerceAtLeast(0L)
        val extra=(100L-elapsed).coerceAtLeast(0L)
        if(time(turn)<=extra){clocks[turn]=0L;tick();return false}
        clocks[turn]=clocks.getValue(turn)-extra
        return true
    }
    private fun play(move:Move,dragged:Boolean) {
        if(finished)return
        tick();if(finished||move !in legal)return
        val moving=position.getValue(move.from)
        val castling=moving.kind()=="KING"&&abs(file(move.from)-file(move.to))==2
        val capture=position[move.to]!=Piece.NONE || moving.kind()=="PAWN"&&file(move.from)!=file(move.to)
        val motion=mutableListOf(Motion(move.from,move.to,if(move.promotion!=Piece.NONE)move.promotion else moving))
        if(castling){
            val r=rank(move.from);val right=file(move.to)>file(move.from)
            val rf=square(if(right)7 else 0,r);val rt=square(if(right)5 else 3,r)
            motion.add(Motion(rf,rt,position.getValue(rf)))
        }
        val left=time(turn)
        if(!board.doMove(move))return
        history.add(board.fen)
        clocks[turn]=left;moves.add(move);moveClocks.add(left);turn=board.sideToMove;started=now()
        position=snapshot();legal=board.legalMoves().toList()
        checkSquare=if(board.isKingAttacked)position.entries.firstOrNull{it.value==Piece.valueOf(turn.name+"_KING")}?.key else null
        revision++
        last=Played(motion,when{checkSquare!=null->"check";castling->"castle";capture->"capture";else->"move"},dragged,revision)
        if(board.isMated)end(score(opposite(turn)),"Checkmate")
        else if(board.isStaleMate)end("1/2-1/2","Stalemate")
        else if(board.isDraw)end("1/2-1/2","Draw")
    }
    fun pgn():String {
        fun clean(s:String)=s.replace("\\","\\\\").replace("\"","\\\"").replace("\n"," ").replace("\r"," ")
        val tags=linkedMapOf("Event" to "CopyCat offline","Site" to "CopyCat","Date" to java.text.SimpleDateFormat("yyyy.MM.dd",java.util.Locale.US).format(java.util.Date()),"Round" to "1","White" to whiteName,"Black" to blackName,"Result" to result,"TimeControl" to seconds.toString())
        whiteElo?.let{tags["WhiteElo"]=it.toString()};blackElo?.let{tags["BlackElo"]=it.toString()}
        val san=moves.toSanArray()
        fun clockTag(ms:Long)=String.format(java.util.Locale.US,"%d:%02d:%02d.%03d",ms/3600000,(ms/60000)%60,(ms/1000)%60,ms%1000)
        return tags.entries.joinToString("\n"){(k,v)->"[$k \"${clean(v)}\"]"}+"\n\n"+san.mapIndexed{i,s->(if(i%2==0)"${i/2+1}. $s" else s)+" {[%clk "+clockTag(moveClocks[i])+"]}"}.joinToString(" ")+" "+result
    }
}
