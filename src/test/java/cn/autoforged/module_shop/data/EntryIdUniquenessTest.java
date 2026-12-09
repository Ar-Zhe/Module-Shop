package cn.autoforged.module_shop.data;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

/** 任务 8.2：稳定 ID 的生成、判空与「首次出现者保留」的冲突扫描。 */
class EntryIdUniquenessTest {

    @Test
    void newIdsAreWellFormedAndDistinct() {
        String a = EntryIds.newId();
        String b = EntryIds.newId();
        assertTrue(a.startsWith("e-"));
        assertEquals(34, a.length(), "e- + 32 位十六进制");
        assertTrue(a.substring(2).matches("[0-9a-f]{32}"));
        assertNotEquals(a, b);
    }

    @Test
    void blankDetection() {
        assertTrue(EntryIds.isBlank(null));
        assertTrue(EntryIds.isBlank(""));
        assertTrue(EntryIds.isBlank("   "));
        assertFalse(EntryIds.isBlank("e-1"));
    }

    @Test
    void collisionScanKeepsFirstOccurrenceAndFlagsTheRest() {
        List<String> ids = List.of("e-a", "e-b", "e-a", "e-c", "e-b");
        assertArrayEquals(new int[] {2, 4}, EntryIds.collisionIndexes(ids));
    }

    @Test
    void collisionScanFlagsBlankIdsForRebinding() {
        List<String> ids = new java.util.ArrayList<>();
        ids.add("");
        ids.add("e-a");
        ids.add(null);
        ids.add("  ");
        assertArrayEquals(new int[] {0, 2, 3}, EntryIds.collisionIndexes(ids));
    }

    @Test
    void collisionScanIsEmptyWhenAllUnique() {
        assertEquals(0, EntryIds.collisionIndexes(List.of("e-a", "e-b", "e-c")).length);
        assertEquals(0, EntryIds.collisionIndexes(List.of()).length);
    }
}
