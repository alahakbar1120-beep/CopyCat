package com.copycat.chess

import com.github.bhlangonijr.chesslib.Board
import com.github.bhlangonijr.chesslib.Square
import com.github.bhlangonijr.chesslib.move.Move
import org.junit.Assert.*
import org.junit.Test

class ReplicaOpponentTest {
    @Test fun recordedOpeningOverridesGenericPolicy(){
        val board=Board()
        val legal=board.legalMoves()
        val style=StyleBucket(60)
        style.book[positionKey(board.fen)]=mutableMapOf("d2d4" to 18.0)
        val e4=Move(Square.E2,Square.E4)
        val d4=Move(Square.D2,Square.D4)
        repeat(20){
            assertEquals(d4,ReplicaOpponent.choose(board.fen,legal,0,style,mapOf(e4 to 1.0),null,60000))
        }
    }
    @Test fun fallbackRecognizesFreeQueen(){
        val board=Board().apply{loadFromFen("4k3/8/8/3q4/4P3/8/8/4K3 w - - 0 1")}
        val legal=board.legalMoves()
        val take=Move(Square.E4,Square.D5)
        val scores=ReplicaOpponent.tacticalScores(board.fen,legal)
        assertEquals(take,scores.maxByOrNull{it.value}?.key)
        repeat(5){assertEquals(take,ReplicaOpponent.choose(board.fen,legal,35,null,null,null,10000))}
    }
    @Test fun missingControlBorrowsOnlyOpeningEvidence(){
        val a=StyleBucket(60)
        val b=StyleBucket(180)
        val key=positionKey(Board().fen)
        a.book[key]=mutableMapOf("d2d4" to 12.0)
        mergeOpeningEvidence(listOf(a,b))
        assertEquals(6.0,b.sharedBook[key]!!["d2d4"]!!,0.001)
        b.book[key]=mutableMapOf("e2e4" to 4.0)
        mergeOpeningEvidence(listOf(a,b))
        assertNull(b.sharedBook[key])
    }
    @Test fun observedClockBandControlsDelay(){
        val style=StyleBucket(60)
        style.times[style.timeKey(30.0,2)]=MutableList(20){0.35}
        style.times[style.timeKey(2.0,50)]=MutableList(20){0.10}
        repeat(10){
            assertEquals(350L,style.delayMs(30000,2))
            assertEquals(100L,style.delayMs(2000,50))
        }
    }
}
