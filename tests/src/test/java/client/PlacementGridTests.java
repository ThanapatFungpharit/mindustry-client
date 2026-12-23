package client;

import org.junit.jupiter.api.*;

import static mindustry.ui.fragments.PlacementFragment.stepRow;
import static org.junit.jupiter.api.Assertions.*;

public class PlacementGridTests{
    /** Up and down stay in their column and undo each other, however wide the grid is. */
    @Test
    void stepsStayInColumn(){
        for(int width : new int[]{4, 8, 10}){
            for(int size = 1; size <= 35; size++){
                for(int i = 0; i < size; i++){
                    int up = stepRow(i, size, width, true), down = stepRow(i, size, width, false);
                    String at = i + " of " + size + ", width " + width;
                    assertTrue(up >= 0 && up < size && down >= 0 && down < size, at);
                    assertEquals(i % width, up % width, at);
                    assertEquals(i % width, down % width, at);
                    assertEquals(i, stepRow(down, size, width, true), at);
                    assertEquals(i, stepRow(up, size, width, false), at);
                }
            }
        }
    }
}
