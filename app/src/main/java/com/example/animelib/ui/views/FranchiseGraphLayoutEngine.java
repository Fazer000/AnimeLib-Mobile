package com.example.animelib.ui.views;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.example.animelib.models.FranchiseResponse;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Queue;
import java.util.Set;

/**
 * Детерминированный Sugiyama-подобный движок раскладки хронологической карты франшизы (Left-to-Right DAG).
 *
 * Ключевые принципы:
 * 1. Ось X — хронологические слои (колонки) слева направо, сгруппированные по цепочкам продолжений и годам.
 * 2. Основная сюжетная линия (Main Spine) фиксируется по центральной горизонтальной магистрали (row = 0).
 * 3. Сайд-стори, спин-оффы, фильмы, OVA и альтернативные ветки аккуратно ответвляются вверх/вниз
 *    от родительского тайтла с минимизацией пересечений (barycenter ordering) и гарантией 0 наложений.
 * 4. Для каждой связи рассчитываются распределённые порты (чтобы линии не слипались в одну точку)
 *    и обходные коридоры для длинных переходов через промежуточные колонки.
 */
public final class FranchiseGraphLayoutEngine {

    public static final String CATEGORY_SEQUEL = "sequel";
    public static final String CATEGORY_SIDE = "side";
    public static final String CATEGORY_ALTERNATIVE = "alternative";
    public static final String CATEGORY_SUMMARY = "summary";
    public static final String CATEGORY_OTHER = "other";

    private FranchiseGraphLayoutEngine() {
    }

    public static final class Metrics {
        public final float cardWidth;
        public final float cardHeight;
        public final float columnGap;
        public final float rowGap;
        public final float headerBandHeight;
        public final float paddingX;
        public final float paddingY;

        public Metrics(float cardWidth, float cardHeight, float columnGap, float rowGap,
                       float headerBandHeight, float paddingX, float paddingY) {
            this.cardWidth = cardWidth;
            this.cardHeight = cardHeight;
            this.columnGap = columnGap;
            this.rowGap = rowGap;
            this.headerBandHeight = headerBandHeight;
            this.paddingX = paddingX;
            this.paddingY = paddingY;
        }
    }

    public static final class CanonicalLink {
        public final long id;
        public final long sourceId;
        public final long targetId;
        @NonNull
        public final String relation;
        @NonNull
        public final String category;

        public CanonicalLink(long id, long sourceId, long targetId, @NonNull String relation) {
            this.id = id;
            this.sourceId = sourceId;
            this.targetId = targetId;
            this.relation = relation;
            this.category = classifyCategory(relation);
        }
    }

    public static final class NodeLayout {
        public final long id;
        public final int col;
        public final int row;
        public float x;
        public float y;
        public final float width;
        public final float height;
        public final int chronologicalStep;
        public final boolean onMainSpine;
        @Nullable
        public final String incomingRelation;

        public NodeLayout(long id, int col, int row, float x, float y, float width, float height,
                          int chronologicalStep, boolean onMainSpine, @Nullable String incomingRelation) {
            this.id = id;
            this.col = col;
            this.row = row;
            this.x = x;
            this.y = y;
            this.width = width;
            this.height = height;
            this.chronologicalStep = chronologicalStep;
            this.onMainSpine = onMainSpine;
            this.incomingRelation = incomingRelation;
        }
    }

    public static final class EdgeLayout {
        public final long id;
        public final long sourceId;
        public final long targetId;
        @NonNull
        public final String relation;
        @NonNull
        public final String category;
        public int sourcePortIndex;
        public int sourcePortCount = 1;
        public int targetPortIndex;
        public int targetPortCount = 1;
        @Nullable
        public Float bypassLaneY;
        public boolean sameColumnBypass;

        public EdgeLayout(@NonNull CanonicalLink link) {
            this.id = link.id;
            this.sourceId = link.sourceId;
            this.targetId = link.targetId;
            this.relation = link.relation;
            this.category = link.category;
        }
    }

    public static final class ColumnHeader {
        public final int colIndex;
        public final float centerX;
        @NonNull
        public final String label;
        public final int minYear;
        public final int maxYear;

        public ColumnHeader(int colIndex, float centerX, @NonNull String label, int minYear, int maxYear) {
            this.colIndex = colIndex;
            this.centerX = centerX;
            this.label = label;
            this.minYear = minYear;
            this.maxYear = maxYear;
        }
    }

    public static final class LayoutResult {
        @NonNull
        public final Map<Long, NodeLayout> nodes;
        @NonNull
        public final List<EdgeLayout> edges;
        @NonNull
        public final List<ColumnHeader> columns;
        public final float contentWidth;
        public final float contentHeight;
        public final float graphMinX;
        public final float graphMinY;
        public final float graphMaxX;
        public final float graphMaxY;
        public final float headerCenterY;
        public final long focalNodeId;

        public LayoutResult(@NonNull Map<Long, NodeLayout> nodes,
                            @NonNull List<EdgeLayout> edges,
                            @NonNull List<ColumnHeader> columns,
                            float contentWidth, float contentHeight,
                            float graphMinX, float graphMinY, float graphMaxX, float graphMaxY,
                            float headerCenterY, long focalNodeId) {
            this.nodes = nodes;
            this.edges = edges;
            this.columns = columns;
            this.contentWidth = contentWidth;
            this.contentHeight = contentHeight;
            this.graphMinX = graphMinX;
            this.graphMinY = graphMinY;
            this.graphMaxX = graphMaxX;
            this.graphMaxY = graphMaxY;
            this.headerCenterY = headerCenterY;
            this.focalNodeId = focalNodeId;
        }

        public static LayoutResult empty() {
            return new LayoutResult(
                    Collections.emptyMap(), Collections.emptyList(), Collections.emptyList(),
                    0f, 0f, 0f, 0f, 0f, 0f, 0f, -1L
            );
        }
    }

    // ==================== Public Entry Point ====================

    @NonNull
    public static LayoutResult computeLayout(@Nullable FranchiseResponse franchise,
                                             @NonNull List<FranchiseResponse.NodeItem> chronologicalOrder,
                                             @NonNull Metrics metrics) {
        if (franchise == null || franchise.getNodes() == null || franchise.getNodes().isEmpty()) {
            return LayoutResult.empty();
        }

        List<FranchiseResponse.NodeItem> allNodes = franchise.getNodes();
        Map<Long, FranchiseResponse.NodeItem> nodeMap = new LinkedHashMap<>();
        Map<Long, Long> sortKeyMap = new HashMap<>();
        for (FranchiseResponse.NodeItem n : allNodes) {
            if (n == null) continue;
            nodeMap.put(n.getId(), n);
            sortKeyMap.put(n.getId(), computeChronoKey(n));
        }
        if (nodeMap.isEmpty()) return LayoutResult.empty();

        // 1. Chronological step numbering (1..N)
        Map<Long, Integer> stepMap = new HashMap<>();
        int step = 1;
        for (FranchiseResponse.NodeItem n : chronologicalOrder) {
            if (n != null && nodeMap.containsKey(n.getId()) && !stepMap.containsKey(n.getId())) {
                stepMap.put(n.getId(), step++);
            }
        }
        for (FranchiseResponse.NodeItem n : allNodes) {
            if (n != null && !stepMap.containsKey(n.getId())) {
                stepMap.put(n.getId(), step++);
            }
        }

        // Focal node (current anime or earliest)
        long focalId = franchise.getCurrentId();
        if (!nodeMap.containsKey(focalId)) {
            focalId = chronologicalOrder.isEmpty() ? allNodes.get(0).getId() : chronologicalOrder.get(0).getId();
        }

        // 2. Canonicalize, deduplicate, break cycles, and transitively reduce redundant chords
        List<CanonicalLink> links = buildCanonicalLinks(franchise, nodeMap, sortKeyMap);
        links = breakCyclesForDag(links, sortKeyMap);
        links = transitiveReduceDag(links);

        // Build adjacency lists on DAG
        Map<Long, List<CanonicalLink>> outEdges = new HashMap<>();
        Map<Long, List<CanonicalLink>> inEdges = new HashMap<>();
        for (long id : nodeMap.keySet()) {
            outEdges.put(id, new ArrayList<>());
            inEdges.put(id, new ArrayList<>());
        }
        for (CanonicalLink l : links) {
            outEdges.get(l.sourceId).add(l);
            inEdges.get(l.targetId).add(l);
        }

        // 3. Assign chronological columns (X axis)
        Map<Long, Integer> colMap = assignColumns(nodeMap, outEdges, inEdges, sortKeyMap);

        // 4. Extract Main Chronological Spine (row = 0 highway)
        Set<Long> mainSpine = extractMainSpine(nodeMap, outEdges, colMap, sortKeyMap, focalId);

        // 5. Group by columns and compute crossing-minimized rows (Y axis)
        int maxCol = 0;
        for (int c : colMap.values()) {
            if (c > maxCol) maxCol = c;
        }
        Map<Long, Integer> rowMap = assignRows(nodeMap, outEdges, inEdges, colMap, mainSpine, sortKeyMap, maxCol);

        // 6. Convert (col, row) grid to clean pixel world coordinates
        int minRow = Integer.MAX_VALUE;
        int maxRow = Integer.MIN_VALUE;
        for (int r : rowMap.values()) {
            if (r < minRow) minRow = r;
            if (r > maxRow) maxRow = r;
        }

        float colPitch = metrics.cardWidth + metrics.columnGap;
        float rowPitch = metrics.cardHeight + metrics.rowGap;
        float originX = metrics.paddingX;
        float headerTopY = metrics.paddingY;
        float originY = headerTopY + metrics.headerBandHeight;

        Map<Long, NodeLayout> nodeLayouts = new LinkedHashMap<>();
        float graphMinX = Float.MAX_VALUE;
        float graphMinY = Float.MAX_VALUE;
        float graphMaxX = Float.MIN_VALUE;
        float graphMaxY = Float.MIN_VALUE;

        for (FranchiseResponse.NodeItem item : allNodes) {
            if (item == null) continue;
            long id = item.getId();
            int c = colMap.containsKey(id) ? colMap.get(id) : 0;
            int r = rowMap.containsKey(id) ? rowMap.get(id) : 0;

            float x = originX + c * colPitch;
            float y = originY + (r - minRow) * rowPitch;

            if (x < graphMinX) graphMinX = x;
            if (y < graphMinY) graphMinY = y;
            if (x + metrics.cardWidth > graphMaxX) graphMaxX = x + metrics.cardWidth;
            if (y + metrics.cardHeight > graphMaxY) graphMaxY = y + metrics.cardHeight;

            String incomingRel = pickPrimaryIncomingRelation(inEdges.get(id));
            int chronoStep = stepMap.containsKey(id) ? stepMap.get(id) : 0;

            nodeLayouts.put(id, new NodeLayout(
                    id, c, r, x, y, metrics.cardWidth, metrics.cardHeight,
                    chronoStep, mainSpine.contains(id), incomingRel
            ));
        }

        // 7. Build column era/year headers
        List<ColumnHeader> columns = buildColumnHeaders(maxCol, nodeMap, nodeLayouts, originX, colPitch, metrics.cardWidth);

        // 8. Build edge layouts with multi-port distribution & obstacle bypass lanes
        List<EdgeLayout> edgeLayouts = buildEdgeLayouts(links, nodeLayouts, metrics);

        // Expand graphMinY slightly if any bypass arc rises above the topmost card
        float effectiveMinY = graphMinY;
        float effectiveMaxY = graphMaxY;
        for (EdgeLayout e : edgeLayouts) {
            if (e.bypassLaneY != null) {
                if (e.bypassLaneY - metrics.rowGap * 0.5f < effectiveMinY) {
                    effectiveMinY = e.bypassLaneY - metrics.rowGap * 0.5f;
                }
                if (e.bypassLaneY + metrics.rowGap * 0.5f > effectiveMaxY) {
                    effectiveMaxY = e.bypassLaneY + metrics.rowGap * 0.5f;
                }
            }
        }

        // Shift everything down if a top bypass arc intruded into the column header band
        float topClearanceNeeded = (headerTopY + metrics.headerBandHeight - metrics.rowGap * 0.25f) - effectiveMinY;
        if (topClearanceNeeded > 0f) {
            for (NodeLayout nl : nodeLayouts.values()) {
                nl.y += topClearanceNeeded;
            }
            for (EdgeLayout el : edgeLayouts) {
                if (el.bypassLaneY != null) {
                    el.bypassLaneY = el.bypassLaneY + topClearanceNeeded;
                }
            }
            graphMinY += topClearanceNeeded;
            graphMaxY += topClearanceNeeded;
            effectiveMaxY += topClearanceNeeded;
        }

        float contentWidth = Math.max(graphMaxX + metrics.paddingX, metrics.cardWidth + metrics.paddingX * 2f);
        float contentHeight = Math.max(effectiveMaxY + metrics.paddingY, metrics.cardHeight + metrics.paddingY * 2f);
        float headerCenterY = headerTopY + metrics.headerBandHeight * 0.28f;

        return new LayoutResult(
                nodeLayouts,
                edgeLayouts,
                columns,
                contentWidth,
                contentHeight,
                graphMinX,
                headerTopY,
                graphMaxX,
                effectiveMaxY,
                headerCenterY,
                focalId
        );
    }

    // ==================== Step 2: Canonical Links & DAG Cleanup ====================

    @NonNull
    private static List<CanonicalLink> buildCanonicalLinks(@NonNull FranchiseResponse franchise,
                                                           @NonNull Map<Long, FranchiseResponse.NodeItem> nodeMap,
                                                           @NonNull Map<Long, Long> sortKeyMap) {
        if (franchise.getLinks() == null) return Collections.emptyList();
        Map<String, CanonicalLink> dedup = new LinkedHashMap<>();

        for (FranchiseResponse.LinkItem link : franchise.getLinks()) {
            if (link == null) continue;
            long s = link.getSourceId();
            long t = link.getTargetId();
            if (s <= 0 || t <= 0 || s == t) continue;
            if (!nodeMap.containsKey(s) || !nodeMap.containsKey(t)) continue;

            String rel = link.getRelation() != null ? link.getRelation().toLowerCase(Locale.ROOT).trim() : "";
            long normSource = s;
            long normTarget = t;
            String normRel = rel;

            if ("prequel".equals(rel)) {
                normSource = t;
                normTarget = s;
                normRel = "sequel";
            } else if ("parent_story".equals(rel) || "full_story".equals(rel)) {
                normSource = t;
                normTarget = s;
                normRel = "side_story";
            } else if ("sequel".equals(rel) || "side_story".equals(rel)
                    || "spin_off".equals(rel) || "summary".equals(rel)) {
                normSource = s;
                normTarget = t;
            } else {
                long ks = sortKeyMap.containsKey(s) ? sortKeyMap.get(s) : 0L;
                long kt = sortKeyMap.containsKey(t) ? sortKeyMap.get(t) : 0L;
                if (ks > kt || (ks == kt && s > t)) {
                    normSource = t;
                    normTarget = s;
                }
            }

            String pairKey = Math.min(s, t) + "_" + Math.max(s, t);
            CanonicalLink candidate = new CanonicalLink(link.getId(), normSource, normTarget, normRel);
            CanonicalLink existing = dedup.get(pairKey);
            if (existing == null || getRelationPriority(candidate.relation) < getRelationPriority(existing.relation)) {
                dedup.put(pairKey, candidate);
            }
        }

        return new ArrayList<>(dedup.values());
    }

    /**
     * Гарантирует отсутствие направленных циклов в графе: при обнаружении цикла
     * разворачивает обратное ребро по хронологическому ключу.
     */
    @NonNull
    private static List<CanonicalLink> breakCyclesForDag(@NonNull List<CanonicalLink> links,
                                                         @NonNull Map<Long, Long> sortKeyMap) {
        List<CanonicalLink> safe = new ArrayList<>(links.size());
        Map<Long, Set<Long>> adj = new HashMap<>();

        // Process stronger chronological relations first so sequel chains stay intact
        List<CanonicalLink> ordered = new ArrayList<>(links);
        Collections.sort(ordered, (a, b) -> {
            int p = Integer.compare(getRelationPriority(a.relation), getRelationPriority(b.relation));
            if (p != 0) return p;
            long ka = sortKeyMap.containsKey(a.sourceId) ? sortKeyMap.get(a.sourceId) : 0L;
            long kb = sortKeyMap.containsKey(b.sourceId) ? sortKeyMap.get(b.sourceId) : 0L;
            return Long.compare(ka, kb);
        });

        for (CanonicalLink l : ordered) {
            if (isReachable(adj, l.targetId, l.sourceId)) {
                // Adding source -> target would create a cycle; reverse it if safe, else skip
                if (!isReachable(adj, l.sourceId, l.targetId)) {
                    CanonicalLink reversed = new CanonicalLink(l.id, l.targetId, l.sourceId, l.relation);
                    safe.add(reversed);
                    adj.computeIfAbsent(reversed.sourceId, k -> new HashSet<>()).add(reversed.targetId);
                }
            } else {
                safe.add(l);
                adj.computeIfAbsent(l.sourceId, k -> new HashSet<>()).add(l.targetId);
            }
        }
        return safe;
    }

    /**
     * Направленная транзитивная редукция: убирает избыточное ребро u -> v,
     * если уже существует направленный путь u -> ... -> v длиной >= 2.
     * Сохраняет полную связность графа и радикально уменьшает визуальный шум.
     */
    @NonNull
    private static List<CanonicalLink> transitiveReduceDag(@NonNull List<CanonicalLink> links) {
        if (links.size() <= 2) return links;

        Map<Long, Set<Long>> adj = new HashMap<>();
        for (CanonicalLink l : links) {
            adj.computeIfAbsent(l.sourceId, k -> new HashSet<>()).add(l.targetId);
        }

        List<CanonicalLink> reduced = new ArrayList<>(links.size());
        for (CanonicalLink l : links) {
            Set<Long> direct = adj.get(l.sourceId);
            if (direct != null) direct.remove(l.targetId);
            boolean redundant = isReachable(adj, l.sourceId, l.targetId);
            if (!redundant) {
                if (direct != null) direct.add(l.targetId);
                reduced.add(l);
            }
        }
        return reduced;
    }

    private static boolean isReachable(@NonNull Map<Long, Set<Long>> adj, long from, long to) {
        if (from == to) return true;
        Set<Long> visited = new HashSet<>();
        Queue<Long> queue = new ArrayDeque<>();
        visited.add(from);
        queue.add(from);
        while (!queue.isEmpty()) {
            long curr = queue.poll();
            Set<Long> next = adj.get(curr);
            if (next == null) continue;
            for (long nb : next) {
                if (nb == to) return true;
                if (visited.add(nb)) {
                    queue.add(nb);
                }
            }
        }
        return false;
    }

    // ==================== Step 3: Layered Column Assignment ====================

    @NonNull
    private static Map<Long, Integer> assignColumns(@NonNull Map<Long, FranchiseResponse.NodeItem> nodeMap,
                                                    @NonNull Map<Long, List<CanonicalLink>> outEdges,
                                                    @NonNull Map<Long, List<CanonicalLink>> inEdges,
                                                    @NonNull Map<Long, Long> sortKeyMap) {
        Map<Long, Integer> inDeg = new HashMap<>();
        for (long id : nodeMap.keySet()) {
            inDeg.put(id, inEdges.get(id).size());
        }

        Queue<Long> queue = new ArrayDeque<>();
        List<Long> roots = new ArrayList<>();
        for (Map.Entry<Long, Integer> e : inDeg.entrySet()) {
            if (e.getValue() == 0) roots.add(e.getKey());
        }
        Collections.sort(roots, (a, b) -> Long.compare(sortKeyMap.get(a), sortKeyMap.get(b)));
        queue.addAll(roots);

        Map<Long, Integer> col = new HashMap<>();
        for (long id : nodeMap.keySet()) col.put(id, 0);

        List<Long> topoOrder = new ArrayList<>(nodeMap.size());
        while (!queue.isEmpty()) {
            long u = queue.poll();
            topoOrder.add(u);
            int uCol = col.get(u);
            for (CanonicalLink edge : outEdges.get(u)) {
                long v = edge.targetId;
                int proposed = uCol + 1;
                if (proposed > col.get(v)) {
                    col.put(v, proposed);
                }
                int rem = inDeg.get(v) - 1;
                inDeg.put(v, rem);
                if (rem == 0) {
                    queue.add(v);
                }
            }
        }

        // Tighten roots/prequel-only parents closer to their earliest child to avoid long horizontal stretches
        for (int i = topoOrder.size() - 1; i >= 0; i--) {
            long u = topoOrder.get(i);
            List<CanonicalLink> outs = outEdges.get(u);
            if (inEdges.get(u).isEmpty() && !outs.isEmpty()) {
                int minChildCol = Integer.MAX_VALUE;
                for (CanonicalLink edge : outs) {
                    int childCol = col.get(edge.targetId);
                    if (childCol < minChildCol) minChildCol = childCol;
                }
                if (minChildCol != Integer.MAX_VALUE && minChildCol - 1 > col.get(u)) {
                    col.put(u, minChildCol - 1);
                }
            }
        }

        // Place completely isolated nodes (no incoming and no outgoing edges) by closest release year column
        Map<Integer, Integer> colYearSum = new HashMap<>();
        Map<Integer, Integer> colYearCnt = new HashMap<>();
        for (Map.Entry<Long, Integer> entry : col.entrySet()) {
            long id = entry.getKey();
            if (inEdges.get(id).isEmpty() && outEdges.get(id).isEmpty()) continue;
            FranchiseResponse.NodeItem item = nodeMap.get(id);
            if (item != null && item.getYear() > 0) {
                int c = entry.getValue();
                colYearSum.put(c, colYearSum.getOrDefault(c, 0) + item.getYear());
                colYearCnt.put(c, colYearCnt.getOrDefault(c, 0) + 1);
            }
        }
        if (!colYearCnt.isEmpty()) {
            for (long id : nodeMap.keySet()) {
                if (!inEdges.get(id).isEmpty() || !outEdges.get(id).isEmpty()) continue;
                FranchiseResponse.NodeItem item = nodeMap.get(id);
                if (item == null || item.getYear() <= 0) continue;
                int bestCol = 0;
                int bestDiff = Integer.MAX_VALUE;
                for (Map.Entry<Integer, Integer> entry : colYearCnt.entrySet()) {
                    int c = entry.getKey();
                    int avgYear = colYearSum.get(c) / entry.getValue();
                    int diff = Math.abs(item.getYear() - avgYear);
                    if (diff < bestDiff) {
                        bestDiff = diff;
                        bestCol = c;
                    }
                }
                col.put(id, bestCol);
            }
        }

        // Compress sparse empty column indices (if any)
        List<Integer> distinctCols = new ArrayList<>(new HashSet<>(col.values()));
        Collections.sort(distinctCols);
        Map<Integer, Integer> remap = new HashMap<>();
        for (int idx = 0; idx < distinctCols.size(); idx++) {
            remap.put(distinctCols.get(idx), idx);
        }
        for (Map.Entry<Long, Integer> entry : col.entrySet()) {
            entry.setValue(remap.get(entry.getValue()));
        }

        return col;
    }

    // ==================== Step 4: Main Chronological Spine ====================

    @NonNull
    private static Set<Long> extractMainSpine(@NonNull Map<Long, FranchiseResponse.NodeItem> nodeMap,
                                              @NonNull Map<Long, List<CanonicalLink>> outEdges,
                                              @NonNull Map<Long, Integer> colMap,
                                              @NonNull Map<Long, Long> sortKeyMap,
                                              long focalId) {
        // DP on DAG ordered by column descending to find the highest-scoring chronological sequel chain
        List<Long> sortedIds = new ArrayList<>(nodeMap.keySet());
        Collections.sort(sortedIds, (a, b) -> {
            int c = Integer.compare(colMap.get(b), colMap.get(a));
            if (c != 0) return c;
            return Long.compare(sortKeyMap.get(a), sortKeyMap.get(b));
        });

        Map<Long, Integer> score = new HashMap<>();
        Map<Long, Long> nextOnSpine = new HashMap<>();

        for (long u : sortedIds) {
            FranchiseResponse.NodeItem item = nodeMap.get(u);
            int baseWeight = isMainSeriesKind(item) ? 12 : 4;
            if (u == focalId) baseWeight += 6;

            int bestScore = baseWeight;
            long bestNext = -1L;

            for (CanonicalLink edge : outEdges.get(u)) {
                int edgeBonus;
                if (CATEGORY_SEQUEL.equals(edge.category)) {
                    edgeBonus = 20;
                } else if (CATEGORY_SIDE.equals(edge.category)) {
                    edgeBonus = 4;
                } else {
                    edgeBonus = 1;
                }
                int candScore = baseWeight + edgeBonus + score.getOrDefault(edge.targetId, 0);
                if (candScore > bestScore) {
                    bestScore = candScore;
                    bestNext = edge.targetId;
                }
            }

            score.put(u, bestScore);
            if (bestNext > 0) {
                nextOnSpine.put(u, bestNext);
            }
        }

        long bestStart = -1L;
        int bestTotal = -1;
        for (long id : nodeMap.keySet()) {
            int s = score.getOrDefault(id, 0);
            if (s > bestTotal) {
                bestTotal = s;
                bestStart = id;
            }
        }

        Set<Long> spine = new HashSet<>();
        long curr = bestStart;
        Set<Integer> usedCols = new HashSet<>();
        while (curr > 0 && !spine.contains(curr)) {
            int c = colMap.getOrDefault(curr, 0);
            if (usedCols.add(c)) {
                spine.add(curr);
            }
            Long nxt = nextOnSpine.get(curr);
            curr = nxt != null ? nxt : -1L;
        }
        return spine;
    }

    // ==================== Step 5: Crossing-Minimized Row Assignment ====================

    @NonNull
    private static Map<Long, Integer> assignRows(@NonNull Map<Long, FranchiseResponse.NodeItem> nodeMap,
                                                 @NonNull Map<Long, List<CanonicalLink>> outEdges,
                                                 @NonNull Map<Long, List<CanonicalLink>> inEdges,
                                                 @NonNull Map<Long, Integer> colMap,
                                                 @NonNull Set<Long> mainSpine,
                                                 @NonNull Map<Long, Long> sortKeyMap,
                                                 int maxCol) {
        Map<Integer, List<Long>> byCol = new HashMap<>();
        for (Map.Entry<Long, Integer> e : colMap.entrySet()) {
            byCol.computeIfAbsent(e.getValue(), k -> new ArrayList<>()).add(e.getKey());
        }

        Map<Long, Integer> rowMap = new HashMap<>();

        // Forward sweep (left -> right)
        for (int c = 0; c <= maxCol; c++) {
            List<Long> colNodes = byCol.get(c);
            if (colNodes == null || colNodes.isEmpty()) continue;

            Set<Integer> occupiedRows = new HashSet<>();
            List<Long> nonSpine = new ArrayList<>();

            for (long id : colNodes) {
                if (mainSpine.contains(id) && !occupiedRows.contains(0)) {
                    rowMap.put(id, 0);
                    occupiedRows.add(0);
                } else {
                    nonSpine.add(id);
                }
            }

            // Compute desired barycenter row from placed predecessors
            Map<Long, Float> targetRow = new HashMap<>();
            for (long id : nonSpine) {
                float sum = 0f;
                int cnt = 0;
                for (CanonicalLink in : inEdges.get(id)) {
                    Integer pRow = rowMap.get(in.sourceId);
                    if (pRow != null) {
                        sum += pRow;
                        cnt++;
                    }
                }
                if (cnt > 0) {
                    targetRow.put(id, sum / cnt);
                } else {
                    targetRow.put(id, 0f);
                }
            }

            // Sort non-spine nodes by target barycenter, then relation priority, then chronological date
            Collections.sort(nonSpine, (a, b) -> {
                int cmp = Float.compare(targetRow.get(a), targetRow.get(b));
                if (cmp != 0) return cmp;
                int pa = getRelationPriority(pickPrimaryIncomingRelation(inEdges.get(a)));
                int pb = getRelationPriority(pickPrimaryIncomingRelation(inEdges.get(b)));
                if (pa != pb) return Integer.compare(pa, pb);
                int dk = Long.compare(sortKeyMap.get(a), sortKeyMap.get(b));
                if (dk != 0) return dk;
                return Long.compare(a, b);
            });

            // Assign rows cleanly around each node's desired row, alternating below/above spine for balance
            int toggleSide = 1;
            for (long id : nonSpine) {
                float desired = targetRow.get(id);
                int preferredDirection;
                if (desired > 0.1f) {
                    preferredDirection = 1;
                } else if (desired < -0.1f) {
                    preferredDirection = -1;
                } else {
                    // Alternate +1 / -1 around spine so branches balance cleanly above and below
                    preferredDirection = toggleSide;
                    toggleSide = -toggleSide;
                }
                int anchor = Math.round(desired);
                int chosen = findNearestFreeRow(occupiedRows, anchor, preferredDirection);
                rowMap.put(id, chosen);
                occupiedRows.add(chosen);
            }
        }

        // Backward refinement pass (right -> left) for non-spine roots that had no predecessors on pass 1
        for (int c = maxCol - 1; c >= 0; c--) {
            List<Long> colNodes = byCol.get(c);
            if (colNodes == null || colNodes.isEmpty()) continue;

            // Only refine columns that contain non-spine nodes with outgoing edges but no incoming edges
            boolean hasUnanchoredRoot = false;
            for (long id : colNodes) {
                if (!mainSpine.contains(id) && inEdges.get(id).isEmpty() && !outEdges.get(id).isEmpty()) {
                    hasUnanchoredRoot = true;
                    break;
                }
            }
            if (!hasUnanchoredRoot) continue;

            Set<Integer> occupiedRows = new HashSet<>();
            List<Long> toReassign = new ArrayList<>();
            for (long id : colNodes) {
                if (mainSpine.contains(id) || !inEdges.get(id).isEmpty()) {
                    occupiedRows.add(rowMap.get(id));
                } else {
                    toReassign.add(id);
                }
            }
            for (long id : toReassign) {
                float sum = 0f;
                int cnt = 0;
                for (CanonicalLink out : outEdges.get(id)) {
                    Integer childRow = rowMap.get(out.targetId);
                    if (childRow != null) {
                        sum += childRow;
                        cnt++;
                    }
                }
                int anchor = cnt > 0 ? Math.round(sum / cnt) : rowMap.get(id);
                int dir = anchor < 0 ? -1 : 1;
                int chosen = findNearestFreeRow(occupiedRows, anchor, dir);
                rowMap.put(id, chosen);
                occupiedRows.add(chosen);
            }
        }

        return rowMap;
    }

    private static int findNearestFreeRow(@NonNull Set<Integer> occupied, int anchor, int preferredDir) {
        if (!occupied.contains(anchor)) return anchor;
        for (int delta = 1; delta < 200; delta++) {
            int first = anchor + preferredDir * delta;
            if (!occupied.contains(first)) return first;
            int second = anchor - preferredDir * delta;
            if (!occupied.contains(second)) return second;
        }
        return anchor;
    }

    // ==================== Step 7: Column Era / Year Headers ====================

    @NonNull
    private static List<ColumnHeader> buildColumnHeaders(int maxCol,
                                                         @NonNull Map<Long, FranchiseResponse.NodeItem> nodeMap,
                                                         @NonNull Map<Long, NodeLayout> nodeLayouts,
                                                         float originX,
                                                         float colPitch,
                                                         float cardWidth) {
        List<ColumnHeader> headers = new ArrayList<>();
        for (int c = 0; c <= maxCol; c++) {
            int minYear = Integer.MAX_VALUE;
            int maxYear = Integer.MIN_VALUE;
            int count = 0;
            for (NodeLayout nl : nodeLayouts.values()) {
                if (nl.col != c) continue;
                count++;
                FranchiseResponse.NodeItem item = nodeMap.get(nl.id);
                if (item != null && item.getYear() > 0) {
                    if (item.getYear() < minYear) minYear = item.getYear();
                    if (item.getYear() > maxYear) maxYear = item.getYear();
                }
            }
            if (count == 0) continue;

            float centerX = originX + c * colPitch + cardWidth / 2f;
            String label;
            if (minYear != Integer.MAX_VALUE) {
                label = (minYear == maxYear) ? String.valueOf(minYear) : (minYear + "–" + maxYear);
            } else {
                label = "Этап " + (c + 1);
            }
            headers.add(new ColumnHeader(c, centerX, label,
                    minYear == Integer.MAX_VALUE ? 0 : minYear,
                    maxYear == Integer.MIN_VALUE ? 0 : maxYear));
        }
        return headers;
    }

    // ==================== Step 8: Distributed Ports & Obstacle Bypass Routing ====================

    @NonNull
    private static List<EdgeLayout> buildEdgeLayouts(@NonNull List<CanonicalLink> links,
                                                     @NonNull Map<Long, NodeLayout> nodeLayouts,
                                                     @NonNull Metrics metrics) {
        List<EdgeLayout> edges = new ArrayList<>(links.size());
        Map<Long, List<EdgeLayout>> bySource = new HashMap<>();
        Map<Long, List<EdgeLayout>> byTarget = new HashMap<>();

        for (CanonicalLink l : links) {
            if (!nodeLayouts.containsKey(l.sourceId) || !nodeLayouts.containsKey(l.targetId)) continue;
            EdgeLayout el = new EdgeLayout(l);
            edges.add(el);
            bySource.computeIfAbsent(l.sourceId, k -> new ArrayList<>()).add(el);
            byTarget.computeIfAbsent(l.targetId, k -> new ArrayList<>()).add(el);
        }

        // Sort outgoing ports top-to-bottom by target Y so edges never twist at the exit port
        for (List<EdgeLayout> outList : bySource.values()) {
            Collections.sort(outList, Comparator.comparingDouble(e -> {
                NodeLayout t = nodeLayouts.get(e.targetId);
                return t != null ? (t.y + t.height * 0.5f) : 0f;
            }));
            int n = outList.size();
            for (int i = 0; i < n; i++) {
                outList.get(i).sourcePortIndex = i;
                outList.get(i).sourcePortCount = n;
            }
        }

        // Sort incoming ports top-to-bottom by source Y so arrows land cleanly without crossing
        for (List<EdgeLayout> inList : byTarget.values()) {
            Collections.sort(inList, Comparator.comparingDouble(e -> {
                NodeLayout s = nodeLayouts.get(e.sourceId);
                return s != null ? (s.y + s.height * 0.5f) : 0f;
            }));
            int n = inList.size();
            for (int i = 0; i < n; i++) {
                inList.get(i).targetPortIndex = i;
                inList.get(i).targetPortCount = n;
            }
        }

        // Detect long-span edges that would slice through intermediate cards and assign clear bypass lanes
        int topStagger = 0;
        int bottomStagger = 0;
        float staggerStep = Math.max(8f, metrics.rowGap * 0.32f);

        for (EdgeLayout e : edges) {
            NodeLayout src = nodeLayouts.get(e.sourceId);
            NodeLayout dst = nodeLayouts.get(e.targetId);
            if (src == null || dst == null) continue;

            int minCol = Math.min(src.col, dst.col);
            int maxCol = Math.max(src.col, dst.col);

            if (minCol == maxCol && Math.abs(src.row - dst.row) > 1) {
                e.sameColumnBypass = true;
                continue;
            }

            if (maxCol - minCol <= 1) continue;

            float bandTop = Math.min(src.y, dst.y) - metrics.rowGap * 0.35f;
            float bandBottom = Math.max(src.y + src.height, dst.y + dst.height) + metrics.rowGap * 0.35f;

            boolean obstructed = false;
            float spanMinTop = Float.MAX_VALUE;
            float spanMaxBottom = Float.MIN_VALUE;

            for (NodeLayout other : nodeLayouts.values()) {
                if (other.id == src.id || other.id == dst.id) continue;
                if (other.col > minCol && other.col < maxCol) {
                    if (other.y < spanMinTop) spanMinTop = other.y;
                    if (other.y + other.height > spanMaxBottom) spanMaxBottom = other.y + other.height;
                    if (other.y < bandBottom && (other.y + other.height) > bandTop) {
                        obstructed = true;
                    }
                }
            }

            if (obstructed && spanMinTop < Float.MAX_VALUE) {
                float midY = ((src.y + src.height * 0.5f) + (dst.y + dst.height * 0.5f)) * 0.5f;
                float aboveLane = spanMinTop - metrics.rowGap * 0.55f - topStagger * staggerStep;
                float belowLane = spanMaxBottom + metrics.rowGap * 0.55f + bottomStagger * staggerStep;

                if (Math.abs(midY - aboveLane) <= Math.abs(midY - belowLane)) {
                    e.bypassLaneY = aboveLane;
                    topStagger++;
                } else {
                    e.bypassLaneY = belowLane;
                    bottomStagger++;
                }
            }
        }

        return edges;
    }

    // ==================== Utilities & Relation Classification ====================

    private static long computeChronoKey(@NonNull FranchiseResponse.NodeItem n) {
        long yearPart = n.getYear() > 0 ? ((long) n.getYear() * 10000000000L) : 0L;
        return yearPart + Math.max(0L, n.getDate());
    }

    private static boolean isMainSeriesKind(@Nullable FranchiseResponse.NodeItem item) {
        if (item == null) return false;
        String k = item.getKind().toLowerCase(Locale.ROOT).trim();
        return k.equals("tv") || k.contains("сериал") || k.equals("ona");
    }

    @Nullable
    private static String pickPrimaryIncomingRelation(@Nullable List<CanonicalLink> incoming) {
        if (incoming == null || incoming.isEmpty()) return null;
        CanonicalLink best = incoming.get(0);
        int bestPrio = getRelationPriority(best.relation);
        for (int i = 1; i < incoming.size(); i++) {
            CanonicalLink cand = incoming.get(i);
            int prio = getRelationPriority(cand.relation);
            if (prio < bestPrio) {
                best = cand;
                bestPrio = prio;
            }
        }
        return best.relation;
    }

    public static int getRelationPriority(@Nullable String relation) {
        if (relation == null) return 10;
        switch (relation.toLowerCase(Locale.ROOT).trim()) {
            case "sequel":
                return 1;
            case "prequel":
            case "parent_story":
            case "full_story":
                return 2;
            case "side_story":
                return 3;
            case "spin_off":
                return 4;
            case "summary":
                return 5;
            case "alternative_version":
                return 6;
            case "alternative_setting":
                return 7;
            case "character":
                return 8;
            default:
                return 9;
        }
    }

    @NonNull
    public static String classifyCategory(@Nullable String relation) {
        if (relation == null) return CATEGORY_OTHER;
        String r = relation.toLowerCase(Locale.ROOT).trim();
        switch (r) {
            case "sequel":
            case "prequel":
            case "parent_story":
            case "full_story":
            case "main":
                return CATEGORY_SEQUEL;
            case "side_story":
            case "spin_off":
            case "character":
                return CATEGORY_SIDE;
            case "alternative_version":
            case "alternative_setting":
                return CATEGORY_ALTERNATIVE;
            case "summary":
                return CATEGORY_SUMMARY;
            default:
                if (r.contains("сиквел") || r.contains("приквел") || r.contains("основн")) return CATEGORY_SEQUEL;
                if (r.contains("сайд") || r.contains("спин")) return CATEGORY_SIDE;
                if (r.contains("альтерн")) return CATEGORY_ALTERNATIVE;
                if (r.contains("рекап")) return CATEGORY_SUMMARY;
                return CATEGORY_OTHER;
        }
    }

    @NonNull
    public static String getRelationShortLabel(@Nullable String relation) {
        if (relation == null || relation.trim().isEmpty()) return "Связь";
        switch (relation.toLowerCase(Locale.ROOT).trim()) {
            case "sequel":
                return "Сиквел";
            case "prequel":
                return "Приквел";
            case "parent_story":
            case "full_story":
                return "Основной сюжет";
            case "side_story":
                return "Сайд-стори";
            case "spin_off":
                return "Спин-офф";
            case "summary":
                return "Рекап";
            case "alternative_version":
                return "Альт. версия";
            case "alternative_setting":
                return "Альт. сеттинг";
            case "character":
                return "Персонажи";
            case "other":
                return "Другое";
            default:
                return relation;
        }
    }
}
