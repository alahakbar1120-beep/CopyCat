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
        val policy=ReplicaOpponent.lossMatchedPolicy(scores,emptyMap(),0,false)
        assertEquals(take,policy.maxByOrNull{it.value}?.key)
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
    @Test fun performanceRatingUsesActualResults(){
        val balanced=List(20){1000 to .5}
        val winning=List(20){1000 to 1.0}
        val losing=List(20){1000 to 0.0}
        assertEquals(1000,estimatePerformance(balanced,1000))
        assertTrue(estimatePerformance(winning,1000)!!>1200)
        assertTrue(estimatePerformance(losing,1000)!!<800)
        assertNull(estimatePerformance(listOf(1000 to 1.0),1000))
    }
    @Test fun clockAndPositionContextsAreDistinct(){
        assertEquals("mid:critical:winning",skillContext("mid",2.0,60,350))
        assertEquals("mate_ROOK:normal:balanced",skillContext("mate_ROOK",40.0,60,100))
        val b=Board()
        val s=StyleBucket(60)
        s.moveTimeByPosition[positionKey(b.fen)]=MutableList(8){.22}
        assertEquals(220L,s.delayMs(60000,0,b.fen))
    }
    @Test fun learnedLargeErrorsAreNotFilteredOut(){
        val best=Move(Square.E2,Square.E4)
        val weak=Move(Square.A2,Square.A3)
        val scores=mapOf(best to 100,weak to -800)
        val policy=ReplicaOpponent.lossMatchedPolicy(scores,mapOf(best to .9,weak to .1),900,true)
        assertTrue(policy.getValue(weak)>policy.getValue(best))
        assertEquals(900,ReplicaOpponent.sampleLoss(List(20){900},400))
    }
    @Test fun botScaleIsSeparateAndBounded(){
        assertEquals(1100,approximateBotRating(400))
        assertTrue(approximateBotRating(1200)>approximateBotRating(400))
        assertEquals(3200,approximateBotRating(3200))
    }
}
