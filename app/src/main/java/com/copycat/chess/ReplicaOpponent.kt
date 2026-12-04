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
                    val v=staticValue(b,side)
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
    fun choose(fen:String,legal:List<Move>,ply:Int,style:StyleBucket?,maia:Map<Move,Double>?,sf:Stockfish?,remaining:Long):Move?{
        if(legal.isEmpty())return null
        if(legal.size==1)return legal.first()
        bookMove(fen,legal,ply,style)?.let{return it}
        val board=Board().apply{loadFromFen(fen)}
        val base=if(maia!=null&&maia.isNotEmpty())maia else null
        val prior=style?.personalPolicy(board,legal,ply,base)?:base.orEmpty()
        val phase=phaseKey(board,ply)
        val samples=style?.losses?.get(phase).orEmpty().sorted()
        val rating=style?.rating?:800
        // Loss budget is derived from observed recent mistakes, capped to avoid constant gratuitous blunders.
        val budget=if(samples.size>=12){
            val q=samples[(samples.lastIndex*Random.nextDouble(.25,.85)).roundToInt()]
            (q+35).coerceIn(45,250)
        }else (180-(rating-400)/12).coerceIn(45,170)
        val preferred=prior.entries.sortedByDescending{it.value}.take(5).map{it.key}
        var scores:Map<Move,Int> = emptyMap()
        if(sf!=null){
            val nodes=when{
                remaining<1500->600
                remaining<5000->1400
                (style?.seconds?:60)<=60->2500
                (style?.seconds?:60)<=180->4500
                else->7500
            }
            scores=runCatching{
                val first=sf.candidates(fen,legal,nodes,5)
                val candidates=(first.keys+preferred).distinct()
                if(candidates.size>first.size&&remaining>=4000)sf.candidates(fen,legal,nodes,candidates.size,candidates).ifEmpty{first}
                else first
            }.getOrDefault(emptyMap())
        }
        if(scores.isEmpty())scores=tacticalScores(fen,legal)
        val best=scores.values.maxOrNull()?:return prior.maxByOrNull{it.value}?.key?:legal.first()
        val candidates=scores.filterValues{best-it<=budget}.ifEmpty{scores.filterValues{it==best}}
        val weights=candidates.mapValues{(move,cp)->
            val quality=exp(-(best-cp).toDouble()/max(20.0,budget*.55))
            val preference=if(base!=null) (prior[move]?:0.0).coerceAtLeast(.002).pow(.75)
                else (prior[move]?:1.0).coerceAtLeast(.002).pow(.35)
            quality*preference
        }
        return weightedMove(weights)?:scores.maxByOrNull{it.value}?.key
    }
}
