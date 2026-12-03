package com.copycat.chess

import com.github.bhlangonijr.chesslib.*
import org.junit.Assert.*
import org.junit.Test

class MatchTest {
    private fun game(side:Side=Side.WHITE,now:()->Long={0L})=Match(60,side,"White","Black",700,null,now)
    @Test fun startingMovesAndSelection(){
        val m=game()
        assertEquals(20,m.legal.size)
        m.tap(Square.E2)
        assertEquals(setOf(Square.E3,Square.E4),m.targets())
        m.tap(Square.E4)
        assertEquals(Piece.WHITE_PAWN,m.position[Square.E4])
        assertEquals(Side.BLACK,m.turn)
        assertTrue(m.pgn().contains("1. e4"))
    }
    @Test fun impossibleNowButPotentialPremoves(){
        assertTrue(potential(Piece.WHITE_PAWN,Square.E4,Square.D5))
        assertFalse(potential(Piece.WHITE_PAWN,Square.E4,Square.E7))
        val m=game(Side.BLACK)
        m.request(Square.E7,Square.E5,false)
        m.request(Square.E5,Square.D4,false)
        assertEquals(2,m.queued.size)
        assertEquals(Piece.BLACK_PAWN,m.projected()[Square.D4])
        m.clear()
        assertTrue(m.queued.isEmpty())
    }
    @Test fun monotonicTimeout(){
        var now=0L
        val m=game(now={now})
        now=60001
        m.tick()
        assertEquals("0-1",m.result)
        assertEquals(0L,m.time(Side.WHITE))
    }
    @Test fun clocksChargeOnlyMovingSide(){
        var now=0L
        val m=game(now={now})
        now=1000
        m.request(Square.E2,Square.E4,false)
        now=1500
        assertEquals(59000L,m.time(Side.WHITE))
        assertEquals(59500L,m.time(Side.BLACK))
    }
    @Test fun pgnHasResultAndTimeControl(){
        val m=game()
        m.resign()
        assertTrue(m.pgn().contains("[TimeControl \"60\"]"))
        assertTrue(m.pgn().endsWith("0-1"))
    }
}
