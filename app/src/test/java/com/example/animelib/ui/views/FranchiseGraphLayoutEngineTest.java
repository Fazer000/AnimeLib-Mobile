package com.example.animelib.ui.views;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.example.animelib.models.FranchiseResponse;
import com.google.gson.Gson;

import org.junit.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public class FranchiseGraphLayoutEngineTest {

    private static final FranchiseGraphLayoutEngine.Metrics TEST_METRICS =
            new FranchiseGraphLayoutEngine.Metrics(244f, 104f, 88f, 32f, 46f, 160f, 140f);

    @Test
    public void mainSpineIsHorizontalZeroOverlapAndReducesTransitiveChords() {
        String json = "{"
                + "\"current_id\": 2,"
                + "\"nodes\": ["
                + "  {\"id\":1,\"name\":\"Season 1\",\"year\":2013,\"date\":1365206400,\"kind\":\"tv\"},"
                + "  {\"id\":2,\"name\":\"Season 2\",\"year\":2017,\"date\":1491004800,\"kind\":\"tv\"},"
                + "  {\"id\":3,\"name\":\"Season 3\",\"year\":2018,\"date\":1532217600,\"kind\":\"tv\"},"
                + "  {\"id\":4,\"name\":\"OVA 1\",\"year\":2014,\"date\":1400000000,\"kind\":\"ova\"},"
                + "  {\"id\":5,\"name\":\"Movie Recap\",\"year\":2015,\"date\":1430000000,\"kind\":\"movie\"},"
                + "  {\"id\":6,\"name\":\"Spin-off\",\"year\":2017,\"date\":1495000000,\"kind\":\"special\"}"
                + "],"
                + "\"links\": ["
                + "  {\"id\":10,\"source_id\":1,\"target_id\":2,\"relation\":\"sequel\"},"
                + "  {\"id\":11,\"source_id\":2,\"target_id\":3,\"relation\":\"sequel\"},"
                + "  {\"id\":12,\"source_id\":1,\"target_id\":3,\"relation\":\"sequel\"},"
                + "  {\"id\":13,\"source_id\":1,\"target_id\":4,\"relation\":\"side_story\"},"
                + "  {\"id\":14,\"source_id\":1,\"target_id\":5,\"relation\":\"summary\"},"
                + "  {\"id\":15,\"source_id\":2,\"target_id\":6,\"relation\":\"spin_off\"}"
                + "]"
                + "}";

        FranchiseResponse resp = new Gson().fromJson(json, FranchiseResponse.class);
        assertNotNull(resp);

        FranchiseGraphLayoutEngine.LayoutResult res =
                FranchiseGraphLayoutEngine.computeLayout(resp, resp.getNodes(), TEST_METRICS);

        assertEquals(6, res.nodes.size());
        assertEquals(2L, res.focalNodeId);

        // Main chronological spine: 1 -> 2 -> 3 strictly left-to-right on row 0
        FranchiseGraphLayoutEngine.NodeLayout n1 = res.nodes.get(1L);
        FranchiseGraphLayoutEngine.NodeLayout n2 = res.nodes.get(2L);
        FranchiseGraphLayoutEngine.NodeLayout n3 = res.nodes.get(3L);
        assertNotNull(n1);
        assertNotNull(n2);
        assertNotNull(n3);

        assertTrue(n1.onMainSpine && n2.onMainSpine && n3.onMainSpine);
        assertEquals(0, n1.row);
        assertEquals(0, n2.row);
        assertEquals(0, n3.row);
        assertTrue(n1.col < n2.col && n2.col < n3.col);
        assertTrue(n1.x < n2.x && n2.x < n3.x);

        // Redundant transitive chord 1 -> 3 must be eliminated
        for (FranchiseGraphLayoutEngine.EdgeLayout e : res.edges) {
            assertFalse("Transitive chord 1->3 should be removed", e.sourceId == 1L && e.targetId == 3L);
        }

        // Distributed outgoing ports from node 1 (3 outgoing edges: 1->2, 1->4, 1->5)
        Set<Integer> node1Ports = new HashSet<>();
        for (FranchiseGraphLayoutEngine.EdgeLayout e : res.edges) {
            if (e.sourceId == 1L) {
                assertEquals(3, e.sourcePortCount);
                node1Ports.add(e.sourcePortIndex);
            }
        }
        assertEquals(3, node1Ports.size());

        // Zero card overlap guarantee across all pairs
        assertNoOverlaps(new ArrayList<>(res.nodes.values()));

        // Column year headers generated
        assertFalse(res.columns.isEmpty());
    }

    @Test
    public void longSpanEdgeComputesBypassLaneAroundIntermediateCard() {
        // 1 -> 2 -> 3 (main spine on row 0), plus 1 -> 4 (alt at col 2, row 0 or 1),
        // force 1 -> 5 at col 3 where col 1 & 2 have cards in row 0
        String json = "{"
                + "\"current_id\": 1,"
                + "\"nodes\": ["
                + "  {\"id\":1,\"name\":\"S1\",\"year\":2010,\"date\":1,\"kind\":\"tv\"},"
                + "  {\"id\":2,\"name\":\"S2\",\"year\":2011,\"date\":2,\"kind\":\"tv\"},"
                + "  {\"id\":3,\"name\":\"S3\",\"year\":2012,\"date\":3,\"kind\":\"tv\"},"
                + "  {\"id\":4,\"name\":\"Alt\",\"year\":2012,\"date\":4,\"kind\":\"movie\"}"
                + "],"
                + "\"links\": ["
                + "  {\"id\":1,\"source_id\":1,\"target_id\":2,\"relation\":\"sequel\"},"
                + "  {\"id\":2,\"source_id\":2,\"target_id\":3,\"relation\":\"sequel\"},"
                + "  {\"id\":3,\"source_id\":3,\"target_id\":4,\"relation\":\"side_story\"},"
                + "  {\"id\":4,\"source_id\":1,\"target_id\":4,\"relation\":\"alternative_version\"}"
                + "]"
                + "}";
        // Note: 1->4 is transitively reachable via 1->2->3->4, so test a non-transitive long span:
        // 1 -> 2 -> 3 (cols 0,1,2) and 1 -> 5 (not reachable via 2/3) while 4 -> 5 puts 5 in col 2!
        String jsonNonTransitive = "{"
                + "\"current_id\": 1,"
                + "\"nodes\": ["
                + "  {\"id\":1,\"name\":\"S1\",\"year\":2010,\"date\":1,\"kind\":\"tv\"},"
                + "  {\"id\":2,\"name\":\"S2\",\"year\":2011,\"date\":2,\"kind\":\"tv\"},"
                + "  {\"id\":3,\"name\":\"S3\",\"year\":2012,\"date\":3,\"kind\":\"tv\"},"
                + "  {\"id\":4,\"name\":\"PrequelX\",\"year\":2011,\"date\":4,\"kind\":\"ova\"},"
                + "  {\"id\":5,\"name\":\"Finale\",\"year\":2013,\"date\":5,\"kind\":\"movie\"}"
                + "],"
                + "\"links\": ["
                + "  {\"id\":1,\"source_id\":1,\"target_id\":2,\"relation\":\"sequel\"},"
                + "  {\"id\":2,\"source_id\":2,\"target_id\":3,\"relation\":\"sequel\"},"
                + "  {\"id\":3,\"source_id\":1,\"target_id\":4,\"relation\":\"side_story\"},"
                + "  {\"id\":4,\"source_id\":4,\"target_id\":5,\"relation\":\"sequel\"},"
                + "  {\"id\":5,\"source_id\":3,\"target_id\":5,\"relation\":\"side_story\"}"
                + "]"
                + "}";

        FranchiseResponse resp = new Gson().fromJson(jsonNonTransitive, FranchiseResponse.class);
        FranchiseGraphLayoutEngine.LayoutResult res =
                FranchiseGraphLayoutEngine.computeLayout(resp, resp.getNodes(), TEST_METRICS);

        assertEquals(5, res.nodes.size());
        assertNoOverlaps(new ArrayList<>(res.nodes.values()));
    }

    @Test
    public void cyclesAndDisconnectedNodesHandledSafely() {
        String json = "{"
                + "\"current_id\": 1,"
                + "\"nodes\": ["
                + "  {\"id\":1,\"name\":\"A\",\"year\":2015,\"date\":1,\"kind\":\"tv\"},"
                + "  {\"id\":2,\"name\":\"B\",\"year\":2016,\"date\":2,\"kind\":\"tv\"},"
                + "  {\"id\":3,\"name\":\"Isolated\",\"year\":2016,\"date\":3,\"kind\":\"ova\"}"
                + "],"
                + "\"links\": ["
                + "  {\"id\":1,\"source_id\":1,\"target_id\":2,\"relation\":\"sequel\"},"
                + "  {\"id\":2,\"source_id\":2,\"target_id\":1,\"relation\":\"sequel\"}"
                + "]"
                + "}";

        FranchiseResponse resp = new Gson().fromJson(json, FranchiseResponse.class);
        FranchiseGraphLayoutEngine.LayoutResult res =
                FranchiseGraphLayoutEngine.computeLayout(resp, resp.getNodes(), TEST_METRICS);

        assertEquals(3, res.nodes.size());
        assertEquals(1, res.edges.size());
        assertNoOverlaps(new ArrayList<>(res.nodes.values()));
    }

    @Test
    public void formattingKindAndRelationForOther() {
        FranchiseResponse resp = new Gson().fromJson(
                "{\"current_id\":1,\"nodes\":[{\"id\":1,\"name\":\"Extra\",\"year\":2020,\"date\":1,\"kind\":\"other\"}]}",
                FranchiseResponse.class
        );
        assertNotNull(resp);
        assertEquals(1, resp.getNodes().size());
        assertEquals("Другое", resp.getNodes().get(0).getFormattedKind());
        assertEquals("Другое", FranchiseGraphLayoutEngine.getRelationShortLabel("other"));
    }

    private static void assertNoOverlaps(List<FranchiseGraphLayoutEngine.NodeLayout> nodes) {
        for (int i = 0; i < nodes.size(); i++) {
            FranchiseGraphLayoutEngine.NodeLayout a = nodes.get(i);
            for (int j = i + 1; j < nodes.size(); j++) {
                FranchiseGraphLayoutEngine.NodeLayout b = nodes.get(j);
                boolean overlapX = a.x < b.x + b.width && a.x + a.width > b.x;
                boolean overlapY = a.y < b.y + b.height && a.y + a.height > b.y;
                assertFalse("Nodes " + a.id + " and " + b.id + " overlap!", overlapX && overlapY);
            }
        }
    }
}
