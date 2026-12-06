package com.example.animelib.util.markdown;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.example.animelib.models.ArticleResponse;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Единый чистый парсер Markdown (GitHub Release Notes / GFM) и ProseMirror AST (правила AnimeLib)
 * в общую промежуточную модель блоков ({@link Block}) и инлайн-сегментов ({@link InlineSegment}).
 * Не зависит от Android View/Framework и полностью покрывается JVM unit-тестами.
 */
public final class RichDocumentParser {

    private static final Pattern PATTERN_ORDERED_ITEM = Pattern.compile("^(\\d{1,6})[.)]\\s+(.*)$");
    private static final Pattern PATTERN_UNORDERED_ITEM = Pattern.compile("^[-*+]\\s+(.*)$");
    private static final Pattern PATTERN_TASK_PREFIX = Pattern.compile("^\\[([ xX])]\\s+(.*)$");
    private static final Pattern PATTERN_ATX_HEADING = Pattern.compile("^(#{1,4})\\s+(.+?)(?:\\s+#+)?$");
    private static final Pattern PATTERN_HR = Pattern.compile("^([*_-])(?:\\s*\\1){2,}\\s*$");
    private static final Pattern PATTERN_FENCE = Pattern.compile("^(`{3,}|~{3,})\\s*([a-zA-Z0-9_+.#-]*).*$");
    private static final Pattern PATTERN_CALLOUT = Pattern.compile("^\\[!(NOTE|TIP|IMPORTANT|WARNING|CAUTION)]\\s*$", Pattern.CASE_INSENSITIVE);
    private static final Pattern PATTERN_RULE_NUMBER = Pattern.compile("^(\\d+(?:\\.\\d+)+\\.?|\\d+\\))(?=\\s|$)");
    private static final Pattern PATTERN_URL = Pattern.compile("^https?://[^\\s<>\"']+");
    private static final Pattern PATTERN_BR_TAG = Pattern.compile("^<br\\s*/?>", Pattern.CASE_INSENSITIVE);
    private static final Pattern PATTERN_HTML_LINK = Pattern.compile("^<a\\s+[^>]*href\\s*=\\s*[\"']([^\"']+)[\"'][^>]*>(.*?)</a>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern PATTERN_HTML_TAG = Pattern.compile("^<(b|strong|i|em|u|s|del|code)>(.*?)</\\1>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);

    private RichDocumentParser() {
    }

    // ==================== AST Models ====================

    public abstract static class Block {
    }

    public static final class HeadingBlock extends Block {
        public final int level;
        @NonNull
        public final List<InlineSegment> inlines;

        public HeadingBlock(int level, @NonNull List<InlineSegment> inlines) {
            this.level = Math.max(1, Math.min(4, level));
            this.inlines = inlines;
        }
    }

    public static final class ParagraphBlock extends Block {
        @NonNull
        public final List<InlineSegment> inlines;

        public ParagraphBlock(@NonNull List<InlineSegment> inlines) {
            this.inlines = inlines;
        }
    }

    public static final class ListBlock extends Block {
        public final boolean ordered;
        public final int startIndex;
        @NonNull
        public final List<ListItemBlock> items;

        public ListBlock(boolean ordered, int startIndex, @NonNull List<ListItemBlock> items) {
            this.ordered = ordered;
            this.startIndex = Math.max(1, startIndex);
            this.items = items;
        }
    }

    public static final class ListItemBlock extends Block {
        @Nullable
        public final Boolean taskChecked;
        @NonNull
        public final List<Block> children;

        public ListItemBlock(@Nullable Boolean taskChecked, @NonNull List<Block> children) {
            this.taskChecked = taskChecked;
            this.children = children;
        }
    }

    public static final class BlockquoteBlock extends Block {
        @Nullable
        public final String calloutType;
        @NonNull
        public final List<Block> children;

        public BlockquoteBlock(@Nullable String calloutType, @NonNull List<Block> children) {
            this.calloutType = calloutType;
            this.children = children;
        }
    }

    public static final class CodeBlock extends Block {
        @Nullable
        public final String language;
        @NonNull
        public final String code;

        public CodeBlock(@Nullable String language, @NonNull String code) {
            this.language = (language != null && !language.trim().isEmpty()) ? language.trim() : null;
            this.code = code;
        }
    }

    public static final class DividerBlock extends Block {
    }

    public static final class InlineStyle {
        public static final InlineStyle NORMAL = new InlineStyle(false, false, false, false, false, false, null);

        public final boolean bold;
        public final boolean italic;
        public final boolean underline;
        public final boolean strike;
        public final boolean code;
        public final boolean ruleNumber;
        @Nullable
        public final String linkUrl;

        public InlineStyle(boolean bold, boolean italic, boolean underline, boolean strike,
                           boolean code, boolean ruleNumber, @Nullable String linkUrl) {
            this.bold = bold;
            this.italic = italic;
            this.underline = underline;
            this.strike = strike;
            this.code = code;
            this.ruleNumber = ruleNumber;
            this.linkUrl = linkUrl;
        }

        public InlineStyle withBold() {
            return new InlineStyle(true, italic, underline, strike, code, ruleNumber, linkUrl);
        }

        public InlineStyle withItalic() {
            return new InlineStyle(bold, true, underline, strike, code, ruleNumber, linkUrl);
        }

        public InlineStyle withUnderline() {
            return new InlineStyle(bold, italic, true, strike, code, ruleNumber, linkUrl);
        }

        public InlineStyle withStrike() {
            return new InlineStyle(bold, italic, underline, true, code, ruleNumber, linkUrl);
        }

        public InlineStyle withCode() {
            return new InlineStyle(bold, italic, underline, strike, true, ruleNumber, linkUrl);
        }

        public InlineStyle withRuleNumber() {
            return new InlineStyle(true, italic, underline, strike, code, true, linkUrl);
        }

        public InlineStyle withLink(@Nullable String url) {
            String safeUrl = sanitizeUrl(url);
            return new InlineStyle(bold, italic, underline, strike, code, ruleNumber, safeUrl != null ? safeUrl : linkUrl);
        }
    }

    public static final class InlineSegment {
        @NonNull
        public final String text;
        @NonNull
        public final InlineStyle style;

        public InlineSegment(@NonNull String text, @NonNull InlineStyle style) {
            this.text = text;
            this.style = style;
        }
    }

    // ==================== Markdown Entry Point ====================

    @NonNull
    public static List<Block> parseMarkdown(@Nullable String markdown, boolean highlightRuleNumbers) {
        if (markdown == null || markdown.trim().isEmpty()) {
            return Collections.emptyList();
        }
        String normalized = markdown.replace("\r\n", "\n").replace("\r", "\n");
        String[] lines = normalized.split("\n", -1);
        return parseMarkdownLines(lines, 0, lines.length, highlightRuleNumbers);
    }

    @NonNull
    private static List<Block> parseMarkdownLines(@NonNull String[] lines, int start, int end, boolean highlightRuleNumbers) {
        List<Block> blocks = new ArrayList<>();
        int i = start;

        while (i < end) {
            String rawLine = lines[i];
            String trimmed = rawLine.trim();

            if (trimmed.isEmpty()) {
                i++;
                continue;
            }

            // 1. Fenced code block (``` or ~~~)
            Matcher fenceMatcher = PATTERN_FENCE.matcher(trimmed);
            if (fenceMatcher.matches()) {
                String fenceToken = fenceMatcher.group(1);
                String language = fenceMatcher.group(2);
                char fenceChar = fenceToken != null ? fenceToken.charAt(0) : '`';
                int fenceLen = fenceToken != null ? fenceToken.length() : 3;
                StringBuilder codeSb = new StringBuilder();
                i++;
                while (i < end) {
                    String candidate = lines[i].trim();
                    if (isClosingFence(candidate, fenceChar, fenceLen)) {
                        i++;
                        break;
                    }
                    if (codeSb.length() > 0) codeSb.append('\n');
                    codeSb.append(lines[i]);
                    i++;
                }
                blocks.add(new CodeBlock(language, codeSb.toString()));
                continue;
            }

            // 2. Horizontal rule (---, ***, ___)
            if (PATTERN_HR.matcher(trimmed).matches()) {
                blocks.add(new DividerBlock());
                i++;
                continue;
            }

            // 3. ATX Heading (#, ##, ###, ####)
            Matcher headingMatcher = PATTERN_ATX_HEADING.matcher(trimmed);
            if (headingMatcher.matches()) {
                String hashes = headingMatcher.group(1);
                String titleText = headingMatcher.group(2);
                int level = hashes != null ? hashes.length() : 2;
                List<InlineSegment> inlines = parseInlineMarkdown(titleText != null ? titleText.trim() : "", InlineStyle.NORMAL);
                if (!isSegmentsEmpty(inlines)) {
                    blocks.add(new HeadingBlock(level, inlines));
                }
                i++;
                continue;
            }

            // 4. Blockquote (> ...)
            if (trimmed.startsWith(">")) {
                List<String> quoteLines = new ArrayList<>();
                while (i < end) {
                    String qTrim = lines[i].trim();
                    if (qTrim.startsWith(">")) {
                        String stripped = qTrim.substring(1);
                        if (stripped.startsWith(" ")) stripped = stripped.substring(1);
                        quoteLines.add(stripped);
                        i++;
                    } else if (qTrim.isEmpty()) {
                        break;
                    } else {
                        break;
                    }
                }
                String calloutType = null;
                if (!quoteLines.isEmpty()) {
                    Matcher calloutMatcher = PATTERN_CALLOUT.matcher(quoteLines.get(0).trim());
                    if (calloutMatcher.matches()) {
                        calloutType = calloutMatcher.group(1) != null
                                ? calloutMatcher.group(1).toUpperCase(Locale.ROOT)
                                : null;
                        quoteLines.remove(0);
                    }
                }
                List<Block> innerBlocks = parseMarkdownLines(
                        quoteLines.toArray(new String[0]), 0, quoteLines.size(), highlightRuleNumbers
                );
                if (!innerBlocks.isEmpty()) {
                    blocks.add(new BlockquoteBlock(calloutType, innerBlocks));
                }
                continue;
            }

            // 5. Lists (unordered -, *, + or ordered 1., 1))
            ListLineInfo firstListInfo = matchListLine(rawLine);
            if (firstListInfo != null) {
                int[] cursor = new int[]{i};
                ListBlock listBlock = parseListBlock(lines, cursor, end, firstListInfo.indent, firstListInfo.ordered, highlightRuleNumbers);
                i = cursor[0];
                if (!listBlock.items.isEmpty()) {
                    blocks.add(listBlock);
                }
                continue;
            }

            // 6. Setext heading (Line followed by === or ---)
            if (i + 1 < end) {
                String nextTrim = lines[i + 1].trim();
                if (nextTrim.matches("^={3,}$")) {
                    List<InlineSegment> inlines = parseInlineMarkdown(trimmed, InlineStyle.NORMAL);
                    if (!isSegmentsEmpty(inlines)) {
                        blocks.add(new HeadingBlock(1, inlines));
                    }
                    i += 2;
                    continue;
                } else if (nextTrim.matches("^-{3,}$") && !trimmed.isEmpty()) {
                    List<InlineSegment> inlines = parseInlineMarkdown(trimmed, InlineStyle.NORMAL);
                    if (!isSegmentsEmpty(inlines)) {
                        blocks.add(new HeadingBlock(2, inlines));
                    }
                    i += 2;
                    continue;
                }
            }

            // 7. Paragraph (collects consecutive lines until blank line or block starter)
            StringBuilder paraSb = new StringBuilder();
            while (i < end) {
                String curRaw = lines[i];
                String curTrim = curRaw.trim();
                if (curTrim.isEmpty()) break;
                if (paraSb.length() > 0 && isBlockStarter(curRaw, curTrim)) {
                    break;
                }
                if (paraSb.length() > 0) {
                    paraSb.append('\n');
                }
                // Strip trailing two-space hard break markers or trailing backslash cleanly
                String cleanLine = curTrim.endsWith("\\") && curTrim.length() > 1
                        ? curTrim.substring(0, curTrim.length() - 1)
                        : curTrim;
                paraSb.append(cleanLine);
                i++;
            }

            List<InlineSegment> inlines = parseInlineMarkdown(paraSb.toString(), InlineStyle.NORMAL);
            if (highlightRuleNumbers) {
                inlines = applyRuleNumberHighlight(inlines);
            }
            if (!isSegmentsEmpty(inlines)) {
                blocks.add(new ParagraphBlock(inlines));
            }
        }

        return blocks;
    }

    private static boolean isClosingFence(@NonNull String trimmed, char fenceChar, int minLen) {
        if (trimmed.length() < minLen) return false;
        for (int idx = 0; idx < trimmed.length(); idx++) {
            if (trimmed.charAt(idx) != fenceChar) return false;
        }
        return true;
    }

    private static boolean isBlockStarter(@NonNull String rawLine, @NonNull String trimmed) {
        if (PATTERN_FENCE.matcher(trimmed).matches()) return true;
        if (PATTERN_HR.matcher(trimmed).matches()) return true;
        if (PATTERN_ATX_HEADING.matcher(trimmed).matches()) return true;
        if (trimmed.startsWith(">")) return true;
        return matchListLine(rawLine) != null;
    }

    private static final class ListLineInfo {
        final int indent;
        final boolean ordered;
        final int startNumber;
        @Nullable
        final Boolean taskChecked;
        @NonNull
        final String content;

        ListLineInfo(int indent, boolean ordered, int startNumber, @Nullable Boolean taskChecked, @NonNull String content) {
            this.indent = indent;
            this.ordered = ordered;
            this.startNumber = startNumber;
            this.taskChecked = taskChecked;
            this.content = content;
        }
    }

    @Nullable
    private static ListLineInfo matchListLine(@NonNull String rawLine) {
        int indent = measureIndent(rawLine);
        String trimmed = rawLine.trim();
        if (trimmed.isEmpty()) return null;

        // Avoid treating horizontal rules like "- - -" or "* * *" as list items
        if (PATTERN_HR.matcher(trimmed).matches()) return null;

        Matcher unordered = PATTERN_UNORDERED_ITEM.matcher(trimmed);
        if (unordered.matches()) {
            String rest = unordered.group(1) != null ? unordered.group(1) : "";
            Boolean taskChecked = null;
            Matcher taskMatcher = PATTERN_TASK_PREFIX.matcher(rest);
            if (taskMatcher.matches()) {
                String mark = taskMatcher.group(1);
                taskChecked = mark != null && (mark.equals("x") || mark.equals("X"));
                rest = taskMatcher.group(2) != null ? taskMatcher.group(2) : "";
            }
            return new ListLineInfo(indent, false, 1, taskChecked, rest);
        }

        Matcher ordered = PATTERN_ORDERED_ITEM.matcher(trimmed);
        if (ordered.matches()) {
            int num = 1;
            try {
                String numStr = ordered.group(1);
                if (numStr != null) num = Integer.parseInt(numStr);
            } catch (NumberFormatException ignored) {
            }
            String rest = ordered.group(2) != null ? ordered.group(2) : "";
            return new ListLineInfo(indent, true, num, null, rest);
        }

        return null;
    }

    private static int measureIndent(@NonNull String rawLine) {
        int spaces = 0;
        for (int i = 0; i < rawLine.length(); i++) {
            char c = rawLine.charAt(i);
            if (c == ' ') {
                spaces++;
            } else if (c == '\t') {
                spaces += 2;
            } else {
                break;
            }
        }
        return spaces;
    }

    @NonNull
    private static ListBlock parseListBlock(@NonNull String[] lines,
                                            @NonNull int[] cursor,
                                            int end,
                                            int baseIndent,
                                            boolean ordered,
                                            boolean highlightRuleNumbers) {
        List<ListItemBlock> items = new ArrayList<>();
        int startIndex = 1;
        boolean hasStart = false;

        while (cursor[0] < end) {
            int idx = cursor[0];
            String rawLine = lines[idx];
            String trimmed = rawLine.trim();

            if (trimmed.isEmpty()) {
                // Look ahead past blank lines: if next non-empty line continues same list level, keep going
                int look = idx + 1;
                while (look < end && lines[look].trim().isEmpty()) look++;
                if (look < end) {
                    ListLineInfo nextInfo = matchListLine(lines[look]);
                    if (nextInfo != null && nextInfo.indent == baseIndent && nextInfo.ordered == ordered) {
                        cursor[0] = look;
                        continue;
                    }
                }
                break;
            }

            ListLineInfo info = matchListLine(rawLine);
            if (info == null || info.indent != baseIndent || info.ordered != ordered) {
                break;
            }

            if (!hasStart) {
                startIndex = info.startNumber;
                hasStart = true;
            }

            cursor[0]++;
            List<Block> itemChildren = new ArrayList<>();
            StringBuilder itemTextSb = new StringBuilder(info.content.trim());

            // Consume continuation lines and nested sub-lists belonging to this list item
            while (cursor[0] < end) {
                String nextRaw = lines[cursor[0]];
                String nextTrim = nextRaw.trim();
                if (nextTrim.isEmpty()) {
                    // Check if a nested list or deeply indented continuation follows after a blank line
                    int look = cursor[0] + 1;
                    while (look < end && lines[look].trim().isEmpty()) look++;
                    if (look < end) {
                        ListLineInfo nestedAfterBlank = matchListLine(lines[look]);
                        if (nestedAfterBlank != null && nestedAfterBlank.indent > baseIndent) {
                            cursor[0] = look;
                            continue;
                        }
                    }
                    break;
                }

                ListLineInfo nextInfo = matchListLine(nextRaw);
                if (nextInfo != null) {
                    if (nextInfo.indent > baseIndent) {
                        // Flush current text before adding nested list
                        flushListParagraph(itemChildren, itemTextSb, highlightRuleNumbers);
                        ListBlock subList = parseListBlock(
                                lines, cursor, end, nextInfo.indent, nextInfo.ordered, highlightRuleNumbers
                        );
                        if (!subList.items.isEmpty()) {
                            itemChildren.add(subList);
                        }
                        continue;
                    } else {
                        // Same or lower indent -> next sibling or parent list item
                        break;
                    }
                }

                int nextIndent = measureIndent(nextRaw);
                if (nextIndent > baseIndent && !isBlockStarter(nextRaw, nextTrim)) {
                    if (itemTextSb.length() > 0) itemTextSb.append('\n');
                    itemTextSb.append(nextTrim);
                    cursor[0]++;
                } else {
                    break;
                }
            }

            flushListParagraph(itemChildren, itemTextSb, highlightRuleNumbers);
            if (!itemChildren.isEmpty()) {
                items.add(new ListItemBlock(info.taskChecked, itemChildren));
            }
        }

        return new ListBlock(ordered, startIndex, items);
    }

    private static void flushListParagraph(@NonNull List<Block> itemChildren,
                                           @NonNull StringBuilder sb,
                                           boolean highlightRuleNumbers) {
        if (sb.length() == 0) return;
        List<InlineSegment> inlines = parseInlineMarkdown(sb.toString().trim(), InlineStyle.NORMAL);
        if (highlightRuleNumbers && itemChildren.isEmpty()) {
            inlines = applyRuleNumberHighlight(inlines);
        }
        if (!isSegmentsEmpty(inlines)) {
            itemChildren.add(new ParagraphBlock(inlines));
        }
        sb.setLength(0);
    }

    // ==================== ProseMirror / ArticleResponse AST Entry Point ====================

    @NonNull
    public static List<Block> parseArticleNodes(@Nullable List<ArticleResponse.Node> nodes,
                                                boolean highlightRuleNumbers) {
        if (nodes == null || nodes.isEmpty()) {
            return Collections.emptyList();
        }
        List<Block> blocks = new ArrayList<>();
        for (ArticleResponse.Node node : nodes) {
            if (node == null) continue;
            String type = node.getType() != null ? node.getType() : "";

            switch (type) {
                case "heading": {
                    List<InlineSegment> inlines = collectArticleInlines(node.getContent());
                    if (!isSegmentsEmpty(inlines)) {
                        int level = node.getAttrs() != null ? node.getAttrs().getLevel() : 2;
                        blocks.add(new HeadingBlock(level, inlines));
                    }
                    break;
                }

                case "bulletList":
                case "orderedList": {
                    boolean ordered = "orderedList".equals(type);
                    int startIdx = (ordered && node.getAttrs() != null) ? node.getAttrs().getStart() : 1;
                    List<ListItemBlock> listItems = new ArrayList<>();
                    if (node.getContent() != null) {
                        for (ArticleResponse.Node itemNode : node.getContent()) {
                            if (itemNode == null) continue;
                            List<Block> children = parseArticleListItem(itemNode, highlightRuleNumbers);
                            if (!children.isEmpty()) {
                                listItems.add(new ListItemBlock(null, children));
                            }
                        }
                    }
                    if (!listItems.isEmpty()) {
                        blocks.add(new ListBlock(ordered, startIdx, listItems));
                    }
                    break;
                }

                case "blockquote": {
                    List<Block> children = parseArticleNodes(node.getContent(), highlightRuleNumbers);
                    if (!children.isEmpty()) {
                        blocks.add(new BlockquoteBlock(null, children));
                    }
                    break;
                }

                case "codeBlock": {
                    String plain = extractPlainText(node.getContent());
                    if (!plain.isEmpty()) {
                        blocks.add(new CodeBlock(null, plain));
                    }
                    break;
                }

                case "horizontalRule": {
                    blocks.add(new DividerBlock());
                    break;
                }

                case "paragraph":
                default: {
                    List<InlineSegment> inlines = collectArticleInlines(
                            "text".equals(type) ? Collections.singletonList(node) : node.getContent()
                    );
                    if (isSegmentsEmpty(inlines)) break;

                    // Detect markdown ATX heading written directly inside a ProseMirror paragraph
                    HeadingBlock mdHeading = tryExtractMarkdownHeadingFromSegments(inlines);
                    if (mdHeading != null) {
                        blocks.add(mdHeading);
                        break;
                    }

                    if (highlightRuleNumbers) {
                        inlines = applyRuleNumberHighlight(inlines);
                    }
                    blocks.add(new ParagraphBlock(inlines));
                    break;
                }
            }
        }
        return blocks;
    }

    @NonNull
    private static List<Block> parseArticleListItem(@NonNull ArticleResponse.Node listItem,
                                                    boolean highlightRuleNumbers) {
        List<Block> result = new ArrayList<>();
        if (listItem.getContent() == null || listItem.getContent().isEmpty()) {
            List<InlineSegment> direct = collectArticleInlines(Collections.singletonList(listItem));
            if (highlightRuleNumbers) {
                direct = applyRuleNumberHighlight(direct);
            }
            if (!isSegmentsEmpty(direct)) {
                result.add(new ParagraphBlock(direct));
            }
            return result;
        }

        List<InlineSegment> pendingInlines = new ArrayList<>();
        for (ArticleResponse.Node child : listItem.getContent()) {
            if (child == null) continue;
            String childType = child.getType() != null ? child.getType() : "";
            if ("bulletList".equals(childType) || "orderedList".equals(childType)
                    || "blockquote".equals(childType) || "codeBlock".equals(childType)) {
                flushArticleInlines(result, pendingInlines, highlightRuleNumbers);
                result.addAll(parseArticleNodes(Collections.singletonList(child), highlightRuleNumbers));
            } else {
                List<InlineSegment> part = collectArticleInlines(
                        "text".equals(childType) ? Collections.singletonList(child) : child.getContent()
                );
                if (!isSegmentsEmpty(part)) {
                    if (!pendingInlines.isEmpty()) {
                        pendingInlines.add(new InlineSegment("\n", InlineStyle.NORMAL));
                    }
                    pendingInlines.addAll(part);
                }
            }
        }
        flushArticleInlines(result, pendingInlines, highlightRuleNumbers);
        return result;
    }

    private static void flushArticleInlines(@NonNull List<Block> target,
                                            @NonNull List<InlineSegment> pending,
                                            boolean highlightRuleNumbers) {
        if (isSegmentsEmpty(pending)) {
            pending.clear();
            return;
        }
        List<InlineSegment> copy = new ArrayList<>(pending);
        if (highlightRuleNumbers && target.isEmpty()) {
            copy = applyRuleNumberHighlight(copy);
        }
        target.add(new ParagraphBlock(copy));
        pending.clear();
    }

    @NonNull
    private static List<InlineSegment> collectArticleInlines(@Nullable List<ArticleResponse.Node> nodes) {
        if (nodes == null || nodes.isEmpty()) return Collections.emptyList();
        List<InlineSegment> out = new ArrayList<>();
        for (ArticleResponse.Node child : nodes) {
            if (child == null) continue;
            String type = child.getType() != null ? child.getType() : "";
            if ("text".equals(type)) {
                String text = child.getText() != null ? child.getText() : "";
                if (text.isEmpty()) continue;
                InlineStyle style = buildStyleFromMarks(child.getMarks());
                if (style.code) {
                    out.add(new InlineSegment(text, style));
                } else {
                    out.addAll(parseInlineMarkdown(text, style));
                }
            } else if ("hardBreak".equals(type)) {
                out.add(new InlineSegment("\n", InlineStyle.NORMAL));
            } else if (child.getContent() != null) {
                out.addAll(collectArticleInlines(child.getContent()));
            }
        }
        return trimTrailingEdgeWhitespace(out);
    }

    @NonNull
    private static InlineStyle buildStyleFromMarks(@Nullable List<ArticleResponse.Mark> marks) {
        InlineStyle style = InlineStyle.NORMAL;
        if (marks == null) return style;
        for (ArticleResponse.Mark mark : marks) {
            if (mark == null || mark.getType() == null) continue;
            switch (mark.getType()) {
                case "bold":
                case "strong":
                    style = style.withBold();
                    break;
                case "italic":
                case "em":
                    style = style.withItalic();
                    break;
                case "underline":
                    style = style.withUnderline();
                    break;
                case "strike":
                    style = style.withStrike();
                    break;
                case "code":
                    style = style.withCode();
                    break;
                case "link":
                    String href = (mark.getAttrs() != null) ? mark.getAttrs().getHref() : null;
                    style = style.withLink(href);
                    break;
            }
        }
        return style;
    }

    @NonNull
    private static String extractPlainText(@Nullable List<ArticleResponse.Node> nodes) {
        if (nodes == null) return "";
        StringBuilder sb = new StringBuilder();
        for (ArticleResponse.Node node : nodes) {
            if (node == null) continue;
            if ("text".equals(node.getType()) && node.getText() != null) {
                sb.append(node.getText());
            } else if ("hardBreak".equals(node.getType())) {
                sb.append('\n');
            } else if (node.getContent() != null) {
                sb.append(extractPlainText(node.getContent()));
            }
        }
        return sb.toString();
    }

    @Nullable
    private static HeadingBlock tryExtractMarkdownHeadingFromSegments(@NonNull List<InlineSegment> inlines) {
        if (inlines.isEmpty()) return null;
        InlineSegment first = inlines.get(0);
        if (first.style.code || first.style.linkUrl != null) return null;
        String text = first.text;
        int lead = 0;
        while (lead < text.length() && text.charAt(lead) == ' ') lead++;
        if (lead >= text.length() || text.charAt(lead) != '#') return null;

        int hashes = 0;
        while (lead + hashes < text.length() && text.charAt(lead + hashes) == '#') hashes++;
        if (hashes < 1 || hashes > 4) return null;
        if (lead + hashes >= text.length() || text.charAt(lead + hashes) != ' ') return null;

        String remainder = text.substring(lead + hashes + 1);
        List<InlineSegment> updated = new ArrayList<>(inlines.size());
        if (!remainder.isEmpty()) {
            updated.add(new InlineSegment(remainder, first.style));
        }
        for (int i = 1; i < inlines.size(); i++) {
            updated.add(inlines.get(i));
        }
        if (isSegmentsEmpty(updated)) return null;
        return new HeadingBlock(hashes, updated);
    }

    // ==================== Inline Markdown Scanner ====================

    @NonNull
    public static List<InlineSegment> parseInlineMarkdown(@Nullable String input, @NonNull InlineStyle baseStyle) {
        if (input == null || input.isEmpty()) {
            return Collections.emptyList();
        }
        List<InlineSegment> result = new ArrayList<>();
        StringBuilder plain = new StringBuilder();
        int n = input.length();
        int i = 0;

        while (i < n) {
            char c = input.charAt(i);

            // 1. Escaped markdown character (\*, \_, \`, \#, \[, \], \~, \\)
            if (c == '\\' && i + 1 < n && isEscapableChar(input.charAt(i + 1))) {
                plain.append(input.charAt(i + 1));
                i += 2;
                continue;
            }

            // 2. Inline code (`code` or ``code``)
            if (c == '`') {
                int tickCount = 0;
                while (i + tickCount < n && input.charAt(i + tickCount) == '`') tickCount++;
                String delim = input.substring(i, i + tickCount);
                int closeIdx = findClosingBackticks(input, i + tickCount, tickCount);
                if (closeIdx != -1) {
                    flushPlain(result, plain, baseStyle);
                    String codeText = input.substring(i + tickCount, closeIdx);
                    if (codeText.length() >= 2 && codeText.startsWith(" ") && codeText.endsWith(" ")
                            && !codeText.trim().isEmpty()) {
                        codeText = codeText.substring(1, codeText.length() - 1);
                    }
                    result.add(new InlineSegment(codeText, baseStyle.withCode()));
                    i = closeIdx + tickCount;
                    continue;
                }
                plain.append(delim);
                i += tickCount;
                continue;
            }

            // 3. Markdown link [label](url)
            if (c == '[') {
                int closeBracket = findMatchingBracket(input, i);
                if (closeBracket != -1 && closeBracket + 1 < n && input.charAt(closeBracket + 1) == '(') {
                    int closeParen = findMatchingParen(input, closeBracket + 1);
                    if (closeParen != -1) {
                        String label = input.substring(i + 1, closeBracket);
                        String rawUrl = input.substring(closeBracket + 2, closeParen).trim();
                        // Strip optional title in quotes: (https://... "title")
                        int spaceIdx = rawUrl.indexOf(' ');
                        if (spaceIdx > 0) {
                            rawUrl = rawUrl.substring(0, spaceIdx);
                        }
                        String safeUrl = sanitizeUrl(rawUrl);
                        flushPlain(result, plain, baseStyle);
                        if (safeUrl != null) {
                            result.addAll(parseInlineMarkdown(label, baseStyle.withLink(safeUrl)));
                        } else {
                            result.addAll(parseInlineMarkdown(label, baseStyle));
                        }
                        i = closeParen + 1;
                        continue;
                    }
                }
            }

            // 4. Autolink <https://...> or inline HTML (<br>, <b>, <i>, <code>, <a href="...">)
            if (c == '<') {
                // <https://...>
                int gtIdx = input.indexOf('>', i + 1);
                if (gtIdx != -1) {
                    String inside = input.substring(i + 1, gtIdx);
                    String safeAuto = sanitizeUrl(inside);
                    if (safeAuto != null && !inside.contains(" ")) {
                        flushPlain(result, plain, baseStyle);
                        result.add(new InlineSegment(safeAuto, baseStyle.withLink(safeAuto)));
                        i = gtIdx + 1;
                        continue;
                    }
                }
                String tail = input.substring(i);
                Matcher brMatcher = PATTERN_BR_TAG.matcher(tail);
                if (brMatcher.find()) {
                    plain.append('\n');
                    i += brMatcher.end();
                    continue;
                }
                Matcher aMatcher = PATTERN_HTML_LINK.matcher(tail);
                if (aMatcher.find()) {
                    String href = aMatcher.group(1);
                    String body = aMatcher.group(2);
                    String safeUrl = sanitizeUrl(href);
                    flushPlain(result, plain, baseStyle);
                    result.addAll(parseInlineMarkdown(
                            decodeHtmlEntities(body != null ? body : ""),
                            safeUrl != null ? baseStyle.withLink(safeUrl) : baseStyle
                    ));
                    i += aMatcher.end();
                    continue;
                }
                Matcher tagMatcher = PATTERN_HTML_TAG.matcher(tail);
                if (tagMatcher.find()) {
                    String tag = tagMatcher.group(1) != null ? tagMatcher.group(1).toLowerCase(Locale.ROOT) : "";
                    String body = tagMatcher.group(2) != null ? tagMatcher.group(2) : "";
                    flushPlain(result, plain, baseStyle);
                    InlineStyle nextStyle = baseStyle;
                    switch (tag) {
                        case "b":
                        case "strong":
                            nextStyle = baseStyle.withBold();
                            break;
                        case "i":
                        case "em":
                            nextStyle = baseStyle.withItalic();
                            break;
                        case "u":
                            nextStyle = baseStyle.withUnderline();
                            break;
                        case "s":
                        case "del":
                            nextStyle = baseStyle.withStrike();
                            break;
                        case "code":
                            nextStyle = baseStyle.withCode();
                            break;
                    }
                    if ("code".equals(tag)) {
                        result.add(new InlineSegment(decodeHtmlEntities(body), nextStyle));
                    } else {
                        result.addAll(parseInlineMarkdown(body, nextStyle));
                    }
                    i += tagMatcher.end();
                    continue;
                }
            }

            // 5. Bare URL autolink (http:// or https://) when not already inside a link
            if (baseStyle.linkUrl == null && c == 'h'
                    && (input.startsWith("https://", i) || input.startsWith("http://", i))
                    && (i == 0 || !Character.isLetterOrDigit(input.charAt(i - 1)))) {
                Matcher urlMatcher = PATTERN_URL.matcher(input.substring(i));
                if (urlMatcher.find()) {
                    String rawUrl = trimUrlTrailingPunctuation(urlMatcher.group(0));
                    String safeUrl = sanitizeUrl(rawUrl);
                    if (safeUrl != null) {
                        flushPlain(result, plain, baseStyle);
                        result.add(new InlineSegment(safeUrl, baseStyle.withLink(safeUrl)));
                        i += rawUrl.length();
                        continue;
                    }
                }
            }

            // 6. ***bold italic*** or ___bold italic___
            if ((c == '*' || c == '_') && i + 2 < n && input.charAt(i + 1) == c && input.charAt(i + 2) == c) {
                if (c == '_' && i > 0 && Character.isLetterOrDigit(input.charAt(i - 1))) {
                    plain.append(c);
                    i++;
                    continue;
                }
                String marker = "" + c + c + c;
                int closeIdx = findEmphasisClose(input, i + 3, marker, c == '_');
                if (closeIdx != -1) {
                    flushPlain(result, plain, baseStyle);
                    result.addAll(parseInlineMarkdown(
                            input.substring(i + 3, closeIdx), baseStyle.withBold().withItalic()
                    ));
                    i = closeIdx + 3;
                    continue;
                }
            }

            // 7. **bold** or __bold__
            if ((c == '*' || c == '_') && i + 1 < n && input.charAt(i + 1) == c) {
                if (c == '_' && i > 0 && Character.isLetterOrDigit(input.charAt(i - 1))) {
                    plain.append(c);
                    i++;
                    continue;
                }
                String marker = "" + c + c;
                int closeIdx = findEmphasisClose(input, i + 2, marker, c == '_');
                if (closeIdx != -1) {
                    flushPlain(result, plain, baseStyle);
                    result.addAll(parseInlineMarkdown(input.substring(i + 2, closeIdx), baseStyle.withBold()));
                    i = closeIdx + 2;
                    continue;
                }
            }

            // 8. ~~strikethrough~~
            if (c == '~' && i + 1 < n && input.charAt(i + 1) == '~') {
                int closeIdx = input.indexOf("~~", i + 2);
                if (closeIdx != -1 && closeIdx > i + 2) {
                    flushPlain(result, plain, baseStyle);
                    result.addAll(parseInlineMarkdown(input.substring(i + 2, closeIdx), baseStyle.withStrike()));
                    i = closeIdx + 2;
                    continue;
                }
            }

            // 9. *italic* or _italic_ (never break snake_case words)
            if (c == '*' || c == '_') {
                boolean validOpen = (i + 1 < n && !Character.isWhitespace(input.charAt(i + 1)));
                if (c == '_' && i > 0 && Character.isLetterOrDigit(input.charAt(i - 1))) {
                    validOpen = false;
                }
                if (validOpen) {
                    int closeIdx = findSingleEmphasisClose(input, i + 1, c);
                    if (closeIdx != -1) {
                        flushPlain(result, plain, baseStyle);
                        result.addAll(parseInlineMarkdown(input.substring(i + 1, closeIdx), baseStyle.withItalic()));
                        i = closeIdx + 1;
                        continue;
                    }
                }
            }

            // 10. HTML entity decoding (&amp; &lt; &gt; &quot; &#39; &nbsp;)
            if (c == '&') {
                int semi = input.indexOf(';', i + 1);
                if (semi != -1 && semi - i <= 8) {
                    String entity = input.substring(i, semi + 1);
                    String decoded = decodeSingleEntity(entity);
                    if (decoded != null) {
                        plain.append(decoded);
                        i = semi + 1;
                        continue;
                    }
                }
            }

            plain.append(c);
            i++;
        }

        flushPlain(result, plain, baseStyle);
        return result;
    }

    // ==================== Helpers ====================

    private static void flushPlain(@NonNull List<InlineSegment> result,
                                   @NonNull StringBuilder plain,
                                   @NonNull InlineStyle style) {
        if (plain.length() > 0) {
            result.add(new InlineSegment(plain.toString(), style));
            plain.setLength(0);
        }
    }

    private static boolean isEscapableChar(char c) {
        return c == '\\' || c == '*' || c == '_' || c == '`' || c == '#'
                || c == '[' || c == ']' || c == '(' || c == ')' || c == '~'
                || c == '>' || c == '<' || c == '-' || c == '+';
    }

    private static int findClosingBackticks(@NonNull String s, int from, int tickCount) {
        int n = s.length();
        int i = from;
        while (i < n) {
            if (s.charAt(i) == '`') {
                int run = 0;
                while (i + run < n && s.charAt(i + run) == '`') run++;
                if (run == tickCount) return i;
                i += run;
            } else {
                i++;
            }
        }
        return -1;
    }

    private static int findMatchingBracket(@NonNull String s, int openIdx) {
        int depth = 0;
        for (int i = openIdx; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' && i + 1 < s.length()) {
                i++;
                continue;
            }
            if (c == '[') depth++;
            else if (c == ']') {
                depth--;
                if (depth == 0) return i;
            }
        }
        return -1;
    }

    private static int findMatchingParen(@NonNull String s, int openIdx) {
        int depth = 0;
        for (int i = openIdx; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' && i + 1 < s.length()) {
                i++;
                continue;
            }
            if (c == '(') depth++;
            else if (c == ')') {
                depth--;
                if (depth == 0) return i;
            }
        }
        return -1;
    }

    private static int findEmphasisClose(@NonNull String s, int from, @NonNull String marker, boolean checkWordBoundary) {
        int len = marker.length();
        int idx = s.indexOf(marker, from);
        while (idx != -1) {
            if (idx > from && s.charAt(idx - 1) != '\\' && !Character.isWhitespace(s.charAt(idx - 1))) {
                boolean boundaryOk = !checkWordBoundary
                        || (idx + len >= s.length() || !Character.isLetterOrDigit(s.charAt(idx + len)));
                if (boundaryOk) return idx;
            }
            idx = s.indexOf(marker, idx + 1);
        }
        return -1;
    }

    private static int findSingleEmphasisClose(@NonNull String s, int from, char marker) {
        int n = s.length();
        for (int i = from; i < n; i++) {
            char c = s.charAt(i);
            if (c == '\\' && i + 1 < n) {
                i++;
                continue;
            }
            if (c == marker) {
                // Skip double-marker runs (** or __)
                if (i + 1 < n && s.charAt(i + 1) == marker) {
                    i++;
                    continue;
                }
                if (i > from && !Character.isWhitespace(s.charAt(i - 1))) {
                    if (marker == '_' && i + 1 < n && Character.isLetterOrDigit(s.charAt(i + 1))) {
                        continue;
                    }
                    return i;
                }
            }
        }
        return -1;
    }

    @NonNull
    private static String trimUrlTrailingPunctuation(@NonNull String url) {
        String out = url;
        while (!out.isEmpty()) {
            char last = out.charAt(out.length() - 1);
            if (last == '.' || last == ',' || last == ';' || last == ':' || last == '!' || last == '?') {
                out = out.substring(0, out.length() - 1);
            } else if (last == ')' && countChar(out, ')') > countChar(out, '(')) {
                out = out.substring(0, out.length() - 1);
            } else if (last == ']' && countChar(out, ']') > countChar(out, '[')) {
                out = out.substring(0, out.length() - 1);
            } else {
                break;
            }
        }
        return out;
    }

    private static int countChar(@NonNull String s, char ch) {
        int count = 0;
        for (int i = 0; i < s.length(); i++) {
            if (s.charAt(i) == ch) count++;
        }
        return count;
    }

    @Nullable
    public static String sanitizeUrl(@Nullable String url) {
        if (url == null) return null;
        String trimmed = url.trim();
        String lower = trimmed.toLowerCase(Locale.ROOT);
        if (lower.startsWith("https://") || lower.startsWith("http://")) {
            return trimmed;
        }
        return null;
    }

    @NonNull
    private static List<InlineSegment> applyRuleNumberHighlight(@NonNull List<InlineSegment> inlines) {
        if (inlines.isEmpty()) return inlines;
        for (int idx = 0; idx < inlines.size(); idx++) {
            InlineSegment seg = inlines.get(idx);
            if (seg.text.trim().isEmpty()) continue;
            if (seg.style.code || seg.style.linkUrl != null) return inlines;

            int leadSpaces = 0;
            while (leadSpaces < seg.text.length() && seg.text.charAt(leadSpaces) == ' ') leadSpaces++;
            String sub = seg.text.substring(leadSpaces);
            Matcher m = PATTERN_RULE_NUMBER.matcher(sub);
            if (m.find()) {
                List<InlineSegment> updated = new ArrayList<>(inlines.size() + 2);
                for (int k = 0; k < idx; k++) updated.add(inlines.get(k));
                if (leadSpaces > 0) {
                    updated.add(new InlineSegment(seg.text.substring(0, leadSpaces), seg.style));
                }
                String numToken = m.group(1);
                if (numToken != null) {
                    updated.add(new InlineSegment(numToken, seg.style.withRuleNumber()));
                }
                String rest = sub.substring(m.end());
                if (!rest.isEmpty()) {
                    updated.add(new InlineSegment(rest, seg.style));
                }
                for (int k = idx + 1; k < inlines.size(); k++) updated.add(inlines.get(k));
                return updated;
            }
            return inlines;
        }
        return inlines;
    }

    @NonNull
    private static List<InlineSegment> trimTrailingEdgeWhitespace(@NonNull List<InlineSegment> inlines) {
        if (inlines.isEmpty()) return inlines;
        int end = inlines.size() - 1;
        while (end >= 0 && inlines.get(end).text.trim().isEmpty()) {
            end--;
        }
        if (end < 0) return Collections.emptyList();
        return new ArrayList<>(inlines.subList(0, end + 1));
    }

    private static boolean isSegmentsEmpty(@NonNull List<InlineSegment> inlines) {
        for (InlineSegment seg : inlines) {
            if (!seg.text.trim().isEmpty()) return false;
        }
        return true;
    }

    @Nullable
    private static String decodeSingleEntity(@NonNull String entity) {
        switch (entity.toLowerCase(Locale.ROOT)) {
            case "&amp;":
                return "&";
            case "&lt;":
                return "<";
            case "&gt;":
                return ">";
            case "&quot;":
                return "\"";
            case "&#39;":
            case "&apos;":
                return "'";
            case "&nbsp;":
                return " ";
            default:
                return null;
        }
    }

    @NonNull
    private static String decodeHtmlEntities(@NonNull String s) {
        return s.replace("&nbsp;", " ")
                .replace("&quot;", "\"")
                .replace("&#39;", "'")
                .replace("&apos;", "'")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&amp;", "&");
    }
}
