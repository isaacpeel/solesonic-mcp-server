package com.solesonic.service.atlassian;

import com.solesonic.model.atlassian.jira.Content;
import com.solesonic.model.atlassian.jira.Description;
import com.solesonic.model.atlassian.jira.TextContent;

import java.util.ArrayList;
import java.util.List;

/**
 * Plain text to and from Atlassian Document Format, the rich-text format of Jira descriptions and comments.
 * <p>
 * Text becomes paragraphs (split on blank lines) and bullet lists (consecutive lines starting with "- " or "* ").
 * Nothing else is interpreted, so text from an agent can't smuggle in links, mentions or macros.
 */
public final class Adf {

    private static final String DOC = "doc";
    private static final String PARAGRAPH = "paragraph";
    private static final String BULLET_LIST = "bulletList";
    private static final String LIST_ITEM = "listItem";
    private static final String TEXT = "text";

    private Adf() {
    }

    public static Description fromText(String text) {
        List<Content> blocks = new ArrayList<>();
        List<String> paragraph = new ArrayList<>();
        List<String> bullets = new ArrayList<>();

        for (String rawLine : (text == null ? "" : text).strip().split("\\R")) {
            String line = rawLine.strip();

            if (line.startsWith("- ") || line.startsWith("* ")) {
                flushParagraph(blocks, paragraph);
                bullets.add(line.substring(2).strip());
            } else if (line.isEmpty()) {
                flushParagraph(blocks, paragraph);
                flushBullets(blocks, bullets);
            } else {
                flushBullets(blocks, bullets);
                paragraph.add(line);
            }
        }

        flushParagraph(blocks, paragraph);
        flushBullets(blocks, bullets);

        return Description.content(blocks).type(DOC).version(1).build();
    }

    private static void flushParagraph(List<Content> blocks, List<String> lines) {
        if (lines.isEmpty()) {
            return;
        }

        blocks.add(Content.content(List.of(TextContent.text(String.join("\n", lines)).type(TEXT).build()))
                .type(PARAGRAPH)
                .build());
        lines.clear();
    }

    private static void flushBullets(List<Content> blocks, List<String> items) {
        if (items.isEmpty()) {
            return;
        }

        List<TextContent> listItems = items.stream()
                .filter(item -> !item.isEmpty())
                .map(item -> TextContent.type(LIST_ITEM)
                        .content(List.of(TextContent.type(PARAGRAPH)
                                .content(List.of(TextContent.text(item).type(TEXT).build()))
                                .build()))
                        .build())
                .toList();

        if (!listItems.isEmpty()) {
            blocks.add(Content.content(listItems).type(BULLET_LIST).build());
        }

        items.clear();
    }

    /**
     * The text of a document: paragraphs separated by blank lines, list items as "- " lines.
     */
    public static String toText(Description description) {
        if (description == null || description.content() == null) {
            return "";
        }

        List<String> blocks = new ArrayList<>();

        for (Content block : description.content()) {
            if (block == null || block.content() == null) {
                continue;
            }

            if (BULLET_LIST.equals(block.type())) {
                List<String> items = new ArrayList<>();
                block.content().forEach(item -> items.add("- " + text(item).strip()));
                blocks.add(String.join("\n", items));
            } else {
                StringBuilder builder = new StringBuilder();
                block.content().forEach(child -> builder.append(text(child)));
                blocks.add(builder.toString());
            }
        }

        return String.join("\n\n", blocks.stream().map(String::strip).filter(block -> !block.isEmpty()).toList());
    }

    private static String text(TextContent content) {
        if (content == null) {
            return "";
        }

        StringBuilder builder = new StringBuilder();

        if (content.text() != null) {
            builder.append(content.text());
        }

        if (content.content() != null) {
            content.content().forEach(child -> builder.append(text(child)));
        }

        return builder.toString();
    }
}
