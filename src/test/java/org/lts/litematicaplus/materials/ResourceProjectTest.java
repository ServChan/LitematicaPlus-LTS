package org.lts.litematicaplus.materials;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import org.junit.jupiter.api.Test;

class ResourceProjectTest {
    @Test
    void distributesRemainingWorkByDifficultyWithoutOverwritingAssignments() {
        ResourceProject project = ResourceProject.empty().withMaterials(List.of(
                material("obsidian", 32), material("stone", 100), material("quartz", 32), material("dirt", 3)))
                .addCollector("Alex").addCollector("Sam");
        project = project.assign(project.resource("obsidian"), "Alex");
        project = project.weight(project.resource("obsidian"), 3.0);
        project = project.deliver(project.resource("obsidian"), 8);
        project = project.weight(project.resource("quartz"), 4.0);
        project = project.deliver(project.resource("dirt"), 3);

        ResourceProject distributed = project.distribute();
        assertEquals("Alex", distributed.resource("obsidian").collector());
        assertEquals("Sam", distributed.resource("quartz").collector());
        assertEquals("Alex", distributed.resource("stone").collector());
        assertEquals("", distributed.resource("dirt").collector());
        assertEquals(8L, distributed.resource("obsidian").collected());
    }

    private static MaterialReport.Row material(String id, long total) {
        return new MaterialReport.Row(id, id, total, total, 0, 64);
    }
}
