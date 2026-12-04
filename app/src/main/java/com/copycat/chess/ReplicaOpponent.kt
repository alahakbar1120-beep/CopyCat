package com.copycat.chess

import com.github.bhlangonijr.chesslib.*
import com.github.bhlangonijr.chesslib.move.Move
import kotlin.math.*
import kotlin.random.Random

/** Offline opponent only. Learns opening evidence, then constrains the human-like policy by chess quality. */
internal object ReplicaOpponent {
    fun value(p:Piece):Int=when(p.kind()){
        "PAWN"->100;"KNIGHT"->320;"BISHOP"->330;"ROOK"->500;"QUEEN"->900;else->0
    }
    private fun staticValue(b:Board,side:Side):Int{
        var score=0
        for(s in squares){
            val p=b.getPiece(s)
            if(p==Piece.NONE)continue
            val own=if(p.belongs(side))1 else -1
            val center=7-(abs(2*file(s)-7)+abs(2*rank(s)-7))/2
            val advance=if(p.belongs(Side.WHITE))rank(s) else 7-rank(s)
            val bonus=when(p.kind()){
                "PAWN"->advance*7+center*3
                "KNIGHT","BISHOP"->center*12
                "ROOK"->advance*2
                "QUEEN"->center*2
                else->0
            }
            score+=own*(value(p)+bonus)
        }
        return score
    }
    /** Material/position plus the opponent's strongest immediate reply; no random legal-move fallback. */
    fun tacticalScores(fen:String,legal:List<Move>):Map<Move,Int>{
        val b=Board().apply{loadFromFen(fen)}
        val side=b.sideToMove
        return legal.associateWith{m->
            if(!b.doMove(m))return@associateWith -3000
            val reply=b.legalMoves()
            var worst=staticValue(b,side)
            if(reply.isEmpty()){
                worst=if(b.isKingAttacked)3000 else 0
            }else{
                for(r in reply){
                    if(!b.doMove(r))continue
                    val v=if(b.isMated)-3000 else if(b.isStaleMate)0 else staticValue(b,side)
                    b.undoMove()
                    worst=min(worst,v)
                }
            }
            b.undoMove()
            worst
        }
    }
    fun bookMove(fen:String,legal:List<Move>,ply:Int,style:StyleBucket?):Move?{
        if(ply>=60||style==null)return null
        val key=positionKey(fen)
        val direct=style.book[key].orEmpty()
        val shared=style.sharedBook[key].orEmpty()
        val historical=if(direct.isNotEmpty())direct else shared
        val known=legal.mapNotNull{m->historical[moveKey(m)]?.takeIf{it>0.0}?.let{m to it}}.toMap()
        if(known.isEmpty()||(direct.isEmpty()&&known.values.sum()<.5))return null
        val max=known.values.maxOrNull()?:0.0
        return weightedMove(known.filterValues{it>=max*.12})
    }
    fun sampleLoss(samples:List<Int>,rating:Int):Int{
        if(samples.size>=12)return samples.random().coerceIn(0,3000)
        val scale=(180-(rating-400)/14).coerceIn(40,200)
        return when(Random.nextInt(100)){in 0..45->0;in 46..78->scale;in 79..93->scale*2;else->scale*4}
    }
    fun lossMatchedPolicy(scores:Map<Move,Int>,prior:Map<Move,Double>,targetLoss:Int,hasMaia:Boolean):Map<Move,Double>{
        val best=scores.values.maxOrNull()?:return emptyMap()
        val tolerance=(30+targetLoss*.22).coerceIn(30.0,180.0)
        val distances=scores.mapValues{(_,v)->abs((best-v).coerceAtLeast(0)-targetLoss)}
        val nearest=distances.values.minOrNull()?:0
        return scores.mapValues{(m,_)->
            val quality=exp(-(distances.getValue(m)-nearest)/tolerance)
            val preference=if(hasMaia)(prior[m]?:0.0).coerceAtLeast(.0005).pow(.55)
                else (prior[m]?:1.0).coerceAtLeast(.0005).pow(.3)
            quality*preference
        }
    }
    fun choose(fen:String,legal:List<Move>,ply:Int,style:StyleBucket?,maia:Map<Move,Double>?,sf:Stockfish?,remaining:Long,targetMs:Long=500):Move?{
        if(legal.isEmpty())return null
        if(legal.size==1)return legal.first()
        bookMove(fen,legal,ply,style)?.let{return it}
        val board=Board().apply{loadFromFen(fen)}
        val base=if(maia!=null&&maia.isNotEmpty())maia else null
        val prior=style?.personalPolicy(board,legal,ply,base)?:base.orEmpty()
        val phase=phaseKey(board,ply)
        val rating=style?.conditioningRating?:800
        val targetBudget=(targetMs*.60).toInt().coerceIn(25,700)
        val preferred=prior.entries.sortedByDescending{it.value}.take(8).map{it.key}
        // Include weak as well as strong candidates; a top-five-only search systematically
        // removes the original player's errors and produces a much stronger opponent.
        val tactical=tacticalScores(fen,legal)
        var scores=tactical
        if(sf!=null&&remaining>1500&&targetMs>=180){
            val nodes=when{remaining<5000->1800;(style?.seconds?:60)<=60->3500;else->6500}
            val evaluated=runCatching{
                val first=sf.candidates(fen,legal,nodes,5,timeLimitMs=targetBudget)
                val ordered=tactical.entries.sortedByDescending{it.value}
                val spread=listOf(0.0,.25,.5,.75,1.0).map{q->ordered[(q*ordered.lastIndex).roundToInt()].key}
                val candidates=(first.keys+preferred+spread).distinct()
                if(first.isNotEmpty()&&targetMs>=500)
                    sf.candidates(fen,legal,nodes,candidates.size,candidates,timeLimitMs=targetBudget).ifEmpty{first}
                else first
            }.getOrDefault(emptyMap())
            // Keep all legal moves available; normalize the cheaper scores to the engine
            // scale using the median discrepancy on moves evaluated by both.
            if(evaluated.isNotEmpty()){
                val shifts=evaluated.mapNotNull{(m,v)->tactical[m]?.let{v-it}}.sorted()
                val shift=shifts.getOrElse(shifts.size/2){0}
                val top=evaluated.values.maxOrNull()!!
                scores=tactical.mapValues{(m,v)->evaluated[m]?: (v+shift).coerceAtMost(top-10)}
            }
        }
        val best=scores.values.maxOrNull()?:return prior.maxByOrNull{it.value}?.key?:legal.first()
        val contextual=style?.let{it.contextualLosses[skillContext(phase,remaining/1000.0,it.seconds,best)]}.orEmpty()
        val phaseSamples=style?.losses?.get(phase).orEmpty()
        val samples=if(contextual.size>=8)contextual else if(phaseSamples.size>=12)phaseSamples else style?.losses?.values?.flatten().orEmpty()
        val targetLoss=sampleLoss(samples,rating)
        val weights=lossMatchedPolicy(scores,prior,targetLoss,base!=null)
        return weightedMove(weights)?:scores.maxByOrNull{it.value}?.key
    }
}
