package com.copycat.chess

import com.github.bhlangonijr.chesslib.*
import com.github.bhlangonijr.chesslib.move.Move
import org.junit.Assert.*
import org.junit.Test

class ReplicaDataTest {
    @Test fun supportedControlsOnly(){
        assertEquals(60,controlSeconds("60"))
        assertEquals(180,controlSeconds("180+0"))
        assertNull(controlSeconds("180+2"))
        assertNull(controlSeconds("900"))
    }
    @Test fun pgnClocksAndVariations(){
        val moves=mainLine("[Event \"Example\"]\n1.e4 {[%clk 0:00:59.2]} (1. d4) e5 {[%clk 0:00:58]} 2.Nf3 {[%clk 0:00:57.1]} 1-0")
        assertEquals(listOf("e4","e5","Nf3"),moves.map{it.san})
        assertEquals(59.2,moves[0].clock!!,0.001)
        assertEquals(57.1,moves[2].clock!!,0.001)
    }
    @Test fun onlyTargetPlayerMovesAreObserved(){
        val style=StyleBucket(60)
        val pgn="1. e4 {[%clk 0:00:59]} e5 {[%clk 0:00:58]} 2. Nf3 {[%clk 0:00:57]} Nc6 *"
        assertTrue(style.observe(ArchiveGame("x",pgn,60,1000,true,700),1000))
        assertEquals(2,style.plies)
        assertEquals(2,style.times.values.sumOf{it.size})
        assertEquals(700,style.rating)
        assertEquals("e2e4",style.book[positionKey(Board().fen)]!!.keys.single())
    }
    @Test fun modelIndexMapping(){
        assertEquals(12*64+28,MaiaEngine.index(Move(Square.E2,Square.E4),Side.WHITE))
        assertEquals(12*64+28,MaiaEngine.index(Move(Square.E7,Square.E5),Side.BLACK))
        assertEquals(4096+((4*8+4)*4),MaiaEngine.index(Move(Square.E7,Square.E8,Piece.WHITE_QUEEN),Side.WHITE))
    }
}
