package com.example.animelib.util.markdown;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.example.animelib.models.ArticleResponse;
import com.google.gson.Gson;

import org.junit.Test;

import java.util.List;

public class RichDocumentParserTest {

    @Test
    public void parseGithubReleaseChangelogBlocks() {
        String md = "## Что нового\n"
                + "- **Ускорен плеер** AnimeLib с кэшем `hls_playlist_v2`\n"
                + "  - Поддержка _плавной_ смены качества\n"
                + "  - [x] Готовая задача\n"
                + "  - [ ] Запланированная задача\n"
                + "\n"
                + "> [!WARNING]\n"
                + "> Очистите кэш при обновлении с `v1.7`.\n"
                + "\n"
                + "```json\n"
                + "{\"ok\": true}\n"
                + "```\n"
                + "\n"
                + "---\n"
                + "Full Changelog: https://github.com/Fazer000/AnimeLib-Mobile/compare/v1.8.4...v1.8.5.";

        List<RichDocumentParser.Block> blocks = RichDocumentParser.parseMarkdown(md, false);
        assertEquals(6, blocks.size());

        // 1. Heading H2
        assertTrue(blocks.get(0) instanceof RichDocumentParser.HeadingBlock);
        RichDocumentParser.HeadingBlock h2 = (RichDocumentParser.HeadingBlock) blocks.get(0);
        assertEquals(2, h2.level);
        assertEquals("Что нового", concatText(h2.inlines));

        // 2. Unordered list with nested sub-list and task items
        assertTrue(blocks.get(1) instanceof RichDocumentParser.ListBlock);
        RichDocumentParser.ListBlock list = (RichDocumentParser.ListBlock) blocks.get(1);
        assertFalse(list.ordered);
        assertEquals(1, list.items.size());

        RichDocumentParser.ListItemBlock topItem = list.items.get(0);
        assertEquals(2, topItem.children.size()); // paragraph + nested list
        RichDocumentParser.ParagraphBlock topPara = (RichDocumentParser.ParagraphBlock) topItem.children.get(0);
        assertTrue(topPara.inlines.get(0).style.bold);
        assertEquals("Ускорен плеер", topPara.inlines.get(0).text);
        RichDocumentParser.InlineSegment codeSeg = topPara.inlines.get(topPara.inlines.size() - 1);
        assertTrue(codeSeg.style.code);
        assertEquals("hls_playlist_v2", codeSeg.text);

        RichDocumentParser.ListBlock nested = (RichDocumentParser.ListBlock) topItem.children.get(1);
        assertEquals(3, nested.items.size());
        assertNull(nested.items.get(0).taskChecked);
        assertEquals(Boolean.TRUE, nested.items.get(1).taskChecked);
        assertEquals(Boolean.FALSE, nested.items.get(2).taskChecked);

        // 3. Callout Blockquote
        assertTrue(blocks.get(2) instanceof RichDocumentParser.BlockquoteBlock);
        RichDocumentParser.BlockquoteBlock quote = (RichDocumentParser.BlockquoteBlock) blocks.get(2);
        assertEquals("WARNING", quote.calloutType);
        assertEquals(1, quote.children.size());

        // 4. Fenced CodeBlock
        assertTrue(blocks.get(3) instanceof RichDocumentParser.CodeBlock);
        RichDocumentParser.CodeBlock code = (RichDocumentParser.CodeBlock) blocks.get(3);
        assertEquals("json", code.language);
        assertEquals("{\"ok\": true}", code.code);

        // 5. Divider
        assertTrue(blocks.get(4) instanceof RichDocumentParser.DividerBlock);

        // 6. Paragraph with auto-linked URL (trailing period stripped)
        assertTrue(blocks.get(5) instanceof RichDocumentParser.ParagraphBlock);
        RichDocumentParser.ParagraphBlock footer = (RichDocumentParser.ParagraphBlock) blocks.get(5);
        boolean foundLink = false;
        for (RichDocumentParser.InlineSegment seg : footer.inlines) {
            if ("https://github.com/Fazer000/AnimeLib-Mobile/compare/v1.8.4...v1.8.5".equals(seg.style.linkUrl)) {
                foundLink = true;
            }
        }
        assertTrue("Expected auto-linked GitHub compare URL without trailing period", foundLink);
    }

    @Test
    public void parseInlinePreservesSnakeCaseAndRejectsUnsafeUrls() {
        String input = "Переменная my_var_name и [безопасно](https://example.com) и [xss](javascript:alert(1)) и ~~удалено~~";
        List<RichDocumentParser.InlineSegment> segs =
                RichDocumentParser.parseInlineMarkdown(input, RichDocumentParser.InlineStyle.NORMAL);

        boolean hasPlainSnakeCase = false;
        boolean hasSafeLink = false;
        boolean hasStrike = false;

        for (RichDocumentParser.InlineSegment seg : segs) {
            if (seg.text.contains("my_var_name")) {
                assertFalse("snake_case must not become italic", seg.style.italic);
                hasPlainSnakeCase = true;
            }
            if ("безопасно".equals(seg.text)) {
                assertEquals("https://example.com", seg.style.linkUrl);
                hasSafeLink = true;
            }
            if ("xss".equals(seg.text)) {
                assertNull("javascript: URL must be rejected", seg.style.linkUrl);
            }
            if ("удалено".equals(seg.text)) {
                assertTrue(seg.style.strike);
                hasStrike = true;
            }
        }

        assertTrue(hasPlainSnakeCase);
        assertTrue(hasSafeLink);
        assertTrue(hasStrike);
    }

    @Test
    public void parseProseMirrorArticleWithRuleNumbersAndEmbeddedMarkdown() {
        String json = "{"
                + "\"type\":\"doc\","
                + "\"content\":["
                + "  {\"type\":\"paragraph\",\"content\":[{\"type\":\"text\",\"text\":\"## Общие правила\"}]},"
                + "  {\"type\":\"paragraph\",\"content\":[{\"type\":\"text\",\"text\":\"1.2. Запрещены **оскорбления** и `спам`.\"}]},"
                + "  {\"type\":\"codeBlock\",\"content\":[{\"type\":\"text\",\"text\":\"/report reason\"}]}"
                + "]"
                + "}";
        ArticleResponse.DocContent doc = new Gson().fromJson(json, ArticleResponse.DocContent.class);
        assertNotNull(doc);

        List<RichDocumentParser.Block> blocks = RichDocumentParser.parseArticleNodes(doc.getContent(), true);
        assertEquals(3, blocks.size());

        // Markdown heading extracted from paragraph
        assertTrue(blocks.get(0) instanceof RichDocumentParser.HeadingBlock);
        RichDocumentParser.HeadingBlock h = (RichDocumentParser.HeadingBlock) blocks.get(0);
        assertEquals(2, h.level);
        assertEquals("Общие правила", concatText(h.inlines));

        // Rule number highlighted + embedded markdown bold & inline code parsed
        assertTrue(blocks.get(1) instanceof RichDocumentParser.ParagraphBlock);
        RichDocumentParser.ParagraphBlock rulePara = (RichDocumentParser.ParagraphBlock) blocks.get(1);
        assertTrue(rulePara.inlines.get(0).style.ruleNumber);
        assertEquals("1.2.", rulePara.inlines.get(0).text);

        boolean foundBold = false;
        boolean foundCode = false;
        for (RichDocumentParser.InlineSegment seg : rulePara.inlines) {
            if ("оскорбления".equals(seg.text) && seg.style.bold) foundBold = true;
            if ("спам".equals(seg.text) && seg.style.code) foundCode = true;
        }
        assertTrue(foundBold);
        assertTrue(foundCode);

        // ProseMirror codeBlock supported
        assertTrue(blocks.get(2) instanceof RichDocumentParser.CodeBlock);
        assertEquals("/report reason", ((RichDocumentParser.CodeBlock) blocks.get(2)).code);
    }

    private static String concatText(List<RichDocumentParser.InlineSegment> segs) {
        StringBuilder sb = new StringBuilder();
        for (RichDocumentParser.InlineSegment s : segs) sb.append(s.text);
        return sb.toString();
    }
}
