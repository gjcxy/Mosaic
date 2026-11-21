package com.xtfcg.orchestraresearch.rag.document;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Markdown 结构感知分块：标题栈 → 章节 → 块级贪心装填 → 超长块递归下降。
 * 纯函数，由 TextChunker 按开关调用；chunkSize/overlap 语义与 legacy 一致。
 */
final class StructuredChunker {

    private static final Pattern HEADING = Pattern.compile("^(#{1,6})\\s+(.+)$");
    private static final Pattern LIST_ITEM = Pattern.compile("^\\s*(?:[-*+]|\\d+[.)])\\s+.*$");
    private static final Pattern SENTENCE_END = Pattern.compile("(?<=[。！？!?；;\\n])");
    private static final Pattern INLINE_HEADING = Pattern.compile("(?<=[。！？!?；;])(?=#{1,6}\\s)");

    private StructuredChunker() {
    }

    static List<TextChunker.TextChunk> chunk(String text, int chunkSize, int overlap) {
        if (text == null || text.isBlank()) {
            return List.of();
        }
        if (chunkSize <= 0) {
            throw new IllegalArgumentException("chunkSize 必须大于 0，当前值：" + chunkSize);
        }
        var sections = buildSections(parseBlocks(normalize(text)));
        var chunks = new ArrayList<TextChunker.TextChunk>();
        for (var section : mergeSections(sections, chunkSize)) {
            for (var piece : splitSection(section, chunkSize, Math.max(0, overlap))) {
                if (!piece.isBlank()) {
                    chunks.add(new TextChunker.TextChunk(chunks.size(), piece, section.headingPath()));
                }
            }
        }
        return chunks;
    }

    /**
     * 统一换行、拆行内标题、丢弃空标题行；代码围栏内不处理。
     */
    private static String normalize(String text) {
        var normalized = text.replace("\r\n", "\n").replace('\r', '\n');
        var lines = normalized.split("\n", -1);
        var out = new StringBuilder(normalized.length() + 64);
        // 未闭合围栏（docx 解析常见）会让后续标题全部被当代码，整篇放弃围栏保护
        boolean fencesBalanced = hasBalancedFences(java.util.Arrays.asList(lines));
        boolean inFence = false;
        for (var line : lines) {
            if (fencesBalanced && line.stripLeading().startsWith("```")) {
                appendLine(out, line);
                inFence = !inFence;
                continue;
            }
            if (inFence) {
                appendLine(out, line);
                continue;
            }
            // 未闭合围栏的起始标记不是内容，丢弃，避免生成纯标题+``` 的碎片块
            if (!fencesBalanced && line.strip().matches("`{3,}\\w*")) {
                continue;
            }
            if (line.strip().matches("#{1,6}")) {
                continue;
            }
            for (var part : INLINE_HEADING.split(line, -1)) {
                appendLine(out, part);
            }
        }
        return out.toString();
    }

    private static void appendLine(StringBuilder out, String line) {
        if (out.length() > 0) {
            out.append('\n');
        }
        out.append(line);
    }

    private static boolean hasBalancedFences(List<String> lines) {
        long count = lines.stream().filter(line -> line.stripLeading().startsWith("```")).count();
        return count % 2 == 0;
    }

    private static List<Block> parseBlocks(String text) {
        var lines = java.util.Arrays.asList(text.split("\n", -1));
        boolean fencesBalanced = hasBalancedFences(lines);
        var blocks = new ArrayList<Block>();
        int i = 0;
        while (i < lines.size()) {
            int before = i;
            var raw = lines.get(i);
            var line = raw.strip();
            if (line.isEmpty()) {
                i++;
                continue;
            }
            if (fencesBalanced && line.startsWith("```")) {
                var fence = new ArrayList<String>();
                fence.add(raw);
                i++;
                while (i < lines.size()) {
                    fence.add(lines.get(i));
                    if (lines.get(i).strip().startsWith("```")) {
                        i++;
                        break;
                    }
                    i++;
                }
                blocks.add(new Block(Kind.FENCE, 0, "", fence));
                continue;
            }
            var heading = HEADING.matcher(line);
            if (heading.matches()) {
                blocks.add(new Block(Kind.HEADING, heading.group(1).length(), heading.group(2).trim(), List.of()));
                i++;
                continue;
            }
            if (line.startsWith("|")) {
                var table = new ArrayList<String>();
                while (i < lines.size() && lines.get(i).strip().startsWith("|")) {
                    table.add(lines.get(i));
                    i++;
                }
                blocks.add(new Block(Kind.TABLE, 0, "", table));
                continue;
            }
            if (LIST_ITEM.matcher(line).matches()) {
                var list = new ArrayList<String>();
                while (i < lines.size()) {
                    var next = lines.get(i).strip();
                    if (next.isEmpty() || !LIST_ITEM.matcher(next).matches()) {
                        break;
                    }
                    list.add(lines.get(i));
                    i++;
                }
                blocks.add(new Block(Kind.LIST, 0, "", list));
                continue;
            }
            var paragraph = new ArrayList<String>();
            while (i < lines.size()) {
                var next = lines.get(i).strip();
                if (next.isEmpty() || (fencesBalanced && next.startsWith("```"))
                        || next.startsWith("|")
                        || HEADING.matcher(next).matches() || LIST_ITEM.matcher(next).matches()) {
                    break;
                }
                paragraph.add(lines.get(i));
                i++;
            }
            if (!paragraph.isEmpty()) {
                blocks.add(new Block(Kind.PARAGRAPH, 0, "", paragraph));
            }
            // 防御：任何未识别的行也必须消费，避免死循环
            if (i == before) {
                blocks.add(new Block(Kind.PARAGRAPH, 0, "", List.of(raw)));
                i++;
            }
        }
        return blocks;
    }

    private static List<Section> buildSections(List<Block> blocks) {
        var sections = new ArrayList<Section>();
        var stack = new ArrayList<Heading>();
        Section current = null;
        for (var block : blocks) {
            if (block.kind() == Kind.HEADING) {
                if (current != null && current.hasBody()) {
                    sections.add(current);
                }
                while (!stack.isEmpty() && stack.get(stack.size() - 1).level() >= block.level()) {
                    stack.remove(stack.size() - 1);
                }
                stack.add(new Heading(block.level(), block.title()));
                current = new Section(pathOf(stack), parentPathOf(stack), block.level(),
                        headingLine(block.level(), block.title()), new ArrayList<>());
            } else {
                if (current == null) {
                    current = new Section("", "", 0, "", new ArrayList<>());
                }
                current.blocks().add(block);
            }
        }
        if (current != null && current.hasBody()) {
            sections.add(current);
        }
        return sections;
    }

    private static List<Section> mergeSections(List<Section> sections, int chunkSize) {
        var merged = new ArrayList<Section>();
        var pending = new ArrayList<Section>();
        for (int i = 0; i < sections.size(); i++) {
            var section = sections.get(i);
            boolean leaf = i == sections.size() - 1
                    || !sections.get(i + 1).headingPath().startsWith(section.headingPath() + " > ");
            if (!leaf) {
                flushPending(pending, merged);
                merged.add(section);
                continue;
            }
            if (pending.isEmpty()) {
                pending.add(section);
                continue;
            }
            var first = pending.get(0);
            boolean sameParent = !first.headingPath().isBlank()
                    && first.level() == section.level()
                    && first.parentPath().equals(section.parentPath());
            boolean fits = mergeText(pending).length() + 1 + section.text().length() <= chunkSize;
            if (sameParent && fits) {
                pending.add(section);
            } else {
                flushPending(pending, merged);
                pending.add(section);
            }
        }
        flushPending(pending, merged);
        return merged;
    }

    private static void flushPending(List<Section> pending, List<Section> merged) {
        if (pending.isEmpty()) {
            return;
        }
        var first = pending.get(0);
        if (pending.size() == 1) {
            merged.add(first);
            pending.clear();
            return;
        }
        var blocks = new ArrayList<Block>(first.blocks());
        for (int i = 1; i < pending.size(); i++) {
            var section = pending.get(i);
            if (!section.headingLine().isBlank()) {
                blocks.add(new Block(Kind.PARAGRAPH, 0, "", List.of(section.headingLine())));
            }
            blocks.addAll(section.blocks());
        }
        merged.add(new Section(first.headingPath(), first.parentPath(), first.level(),
                first.headingLine(), blocks));
        pending.clear();
    }

    private static String mergeText(List<Section> sections) {
        return sections.stream().map(Section::text).collect(Collectors.joining("\n"));
    }

    private static List<String> splitSection(Section section, int chunkSize, int overlap) {
        var units = new ArrayList<Unit>();
        if (!section.headingLine().isBlank()) {
            units.add(new Unit(section.headingLine(), Kind.PARAGRAPH));
        }
        // 首块为标题预留空间，避免标题单独成块
        int firstLimit = section.headingLine().isBlank()
                ? chunkSize : Math.max(1, chunkSize - section.headingLine().length() - 1);
        boolean firstBlock = true;
        for (var block : section.blocks()) {
            var blockUnits = toUnits(block, firstBlock ? firstLimit : chunkSize);
            units.addAll(blockUnits);
            if (!blockUnits.isEmpty()) {
                firstBlock = false;
            }
        }
        var raw = new ArrayList<String>();
        var current = new StringBuilder();
        for (var unit : units) {
            if (unit.text().isBlank()) {
                continue;
            }
            if (unit.text().length() > chunkSize) {
                flushRaw(current, raw);
                raw.addAll(hardSplit(unit.text(), chunkSize));
                continue;
            }
            if (current.length() > 0 && current.length() + 1 + unit.text().length() > chunkSize) {
                flushRaw(current, raw);
            }
            if (current.length() > 0) {
                current.append('\n');
            }
            current.append(unit.text());
        }
        flushRaw(current, raw);
        return applyOverlap(raw, chunkSize, overlap);
    }

    private static void flushRaw(StringBuilder current, List<String> raw) {
        if (current.length() > 0) {
            raw.add(current.toString());
            current.setLength(0);
        }
    }

    private static List<Unit> toUnits(Block block, int chunkSize) {
        var joined = String.join("\n", block.lines());
        return switch (block.kind()) {
            case TABLE -> joined.length() <= chunkSize
                    ? List.of(new Unit(joined, Kind.TABLE)) : tableUnits(block.lines(), chunkSize);
            case FENCE -> joined.length() <= chunkSize
                    ? List.of(new Unit(joined, Kind.FENCE)) : fenceUnits(block.lines(), chunkSize);
            case LIST -> joined.length() <= chunkSize
                    ? List.of(new Unit(joined, Kind.LIST)) : listUnits(block.lines(), chunkSize);
            default -> joined.length() <= chunkSize
                    ? List.of(new Unit(joined, Kind.PARAGRAPH)) : sentenceUnits(block.lines(), chunkSize);
        };
    }

    private static List<Unit> tableUnits(List<String> lines, int chunkSize) {
        int headerSize = lines.size() >= 2 && isTableSeparator(lines.get(1)) ? 2 : 1;
        var header = lines.subList(0, headerSize);
        var headerText = String.join("\n", header);
        var units = new ArrayList<Unit>();
        var current = new ArrayList<>(header);
        for (var row : lines.subList(headerSize, lines.size())) {
            if (headerText.length() + 1 + row.length() > chunkSize) {
                if (current.size() > header.size()) {
                    units.add(new Unit(String.join("\n", current), Kind.TABLE));
                    current = new ArrayList<>(header);
                }
                for (var piece : hardSplit(row, Math.max(1, chunkSize - headerText.length() - 1))) {
                    units.add(new Unit(headerText + "\n" + piece, Kind.TABLE));
                }
                continue;
            }
            if (String.join("\n", current).length() + 1 + row.length() > chunkSize
                    && current.size() > header.size()) {
                units.add(new Unit(String.join("\n", current), Kind.TABLE));
                current = new ArrayList<>(header);
            }
            current.add(row);
        }
        if (current.size() > header.size()) {
            units.add(new Unit(String.join("\n", current), Kind.TABLE));
        }
        return units;
    }

    private static boolean isTableSeparator(String line) {
        return line.strip().replace("|", "").replace(":", "").replace("-", "").replace(" ", "").isEmpty();
    }

    private static List<Unit> fenceUnits(List<String> lines, int chunkSize) {
        var open = lines.get(0);
        var close = lines.size() > 1 && lines.get(lines.size() - 1).strip().startsWith("```")
                ? lines.get(lines.size() - 1) : "```";
        var body = lines.subList(1, Math.max(1, lines.size() - 1));
        int overhead = open.length() + close.length() + 2;
        int available = Math.max(1, chunkSize - overhead);
        var units = new ArrayList<Unit>();
        var current = new ArrayList<String>();
        for (var line : body) {
            if (line.length() > available) {
                if (!current.isEmpty()) {
                    units.add(wrapFence(open, close, current));
                    current.clear();
                }
                for (var piece : hardSplit(line, available)) {
                    units.add(wrapFence(open, close, List.of(piece)));
                }
                continue;
            }
            int candidate = String.join("\n", current).length() + (current.isEmpty() ? 0 : 1) + line.length();
            if (candidate > available && !current.isEmpty()) {
                units.add(wrapFence(open, close, current));
                current.clear();
            }
            current.add(line);
        }
        if (!current.isEmpty()) {
            units.add(wrapFence(open, close, current));
        }
        return units;
    }

    private static Unit wrapFence(String open, String close, List<String> body) {
        return new Unit(open + "\n" + String.join("\n", body) + "\n" + close, Kind.FENCE);
    }

    private static List<Unit> listUnits(List<String> lines, int chunkSize) {
        var items = new ArrayList<String>();
        var item = new StringBuilder();
        for (var line : lines) {
            if (LIST_ITEM.matcher(line.strip()).matches() && item.length() > 0) {
                items.add(item.toString());
                item.setLength(0);
            }
            if (item.length() > 0) {
                item.append('\n');
            }
            item.append(line);
        }
        if (item.length() > 0) {
            items.add(item.toString());
        }
        var units = new ArrayList<Unit>();
        var packed = new StringBuilder();
        for (var entry : items) {
            if (entry.length() > chunkSize) {
                flushUnit(packed, units, Kind.LIST);
                for (var piece : sentenceSplit(entry, chunkSize)) {
                    units.add(new Unit(piece, Kind.LIST));
                }
                continue;
            }
            if (packed.length() > 0 && packed.length() + 1 + entry.length() > chunkSize) {
                flushUnit(packed, units, Kind.LIST);
            }
            if (packed.length() > 0) {
                packed.append('\n');
            }
            packed.append(entry);
        }
        flushUnit(packed, units, Kind.LIST);
        return units;
    }

    private static void flushUnit(StringBuilder packed, List<Unit> units, Kind kind) {
        if (packed.length() > 0) {
            units.add(new Unit(packed.toString(), kind));
            packed.setLength(0);
        }
    }

    private static List<Unit> sentenceUnits(List<String> lines, int chunkSize) {
        var text = String.join("\n", lines);
        return sentenceSplit(text, chunkSize).stream()
                .map(piece -> new Unit(piece, Kind.PARAGRAPH))
                .toList();
    }

    private static List<String> sentenceSplit(String text, int chunkSize) {
        var pieces = new ArrayList<String>();
        var current = new StringBuilder();
        for (var sentence : SENTENCE_END.split(text, -1)) {
            if (sentence.isBlank()) {
                continue;
            }
            if (sentence.length() > chunkSize) {
                if (current.length() > 0) {
                    pieces.add(current.toString());
                    current.setLength(0);
                }
                pieces.addAll(hardSplit(sentence, chunkSize));
                continue;
            }
            if (current.length() > 0 && current.length() + sentence.length() > chunkSize) {
                pieces.add(current.toString());
                current.setLength(0);
            }
            current.append(sentence);
        }
        if (current.length() > 0) {
            pieces.add(current.toString());
        }
        return pieces;
    }

    private static List<String> hardSplit(String text, int chunkSize) {
        var pieces = new ArrayList<String>();
        for (int i = 0; i < text.length(); i += chunkSize) {
            pieces.add(text.substring(i, Math.min(text.length(), i + chunkSize)));
        }
        return pieces;
    }

    private static List<String> applyOverlap(List<String> raw, int chunkSize, int overlap) {
        if (overlap <= 0 || raw.size() <= 1) {
            return raw;
        }
        var result = new ArrayList<String>();
        result.add(raw.get(0));
        for (int i = 1; i < raw.size(); i++) {
            var previous = result.get(result.size() - 1);
            var current = raw.get(i);
            if (isStructuredChunk(previous) || isStructuredChunk(current)) {
                result.add(current);
                continue;
            }
            var tail = tailBySentence(previous, overlap);
            if (!tail.isBlank() && tail.length() + 1 + current.length() <= chunkSize) {
                result.add(tail + "\n" + current);
            } else {
                result.add(current);
            }
        }
        return result;
    }

    private static boolean isStructuredChunk(String text) {
        var trimmed = text.stripLeading();
        return trimmed.startsWith("|") || trimmed.startsWith("```");
    }

    /**
     * 从上一块尾部回退整句，总量不超过 overlap；最后一句都放不下时放弃 overlap。
     */
    private static String tailBySentence(String text, int overlap) {
        var sentences = SENTENCE_END.split(text, -1);
        var tail = new StringBuilder();
        for (int i = sentences.length - 1; i >= 0; i--) {
            var sentence = sentences[i];
            if (sentence.isBlank()) {
                continue;
            }
            if (sentence.length() > overlap || tail.length() + sentence.length() > overlap) {
                break;
            }
            tail.insert(0, sentence);
        }
        return tail.toString().strip();
    }

    private static String pathOf(List<Heading> stack) {
        return stack.stream()
                .map(h -> "#".repeat(h.level()) + " " + h.title())
                .collect(Collectors.joining(" > "));
    }

    private static String parentPathOf(List<Heading> stack) {
        return stack.size() <= 1 ? "" : pathOf(stack.subList(0, stack.size() - 1));
    }

    private static String headingLine(int level, String title) {
        return "#".repeat(level) + " " + title;
    }

    private enum Kind { HEADING, PARAGRAPH, LIST, TABLE, FENCE }

    private record Block(Kind kind, int level, String title, List<String> lines) {
    }

    private record Heading(int level, String title) {
    }

    private record Section(String headingPath, String parentPath, int level,
                           String headingLine, List<Block> blocks) {
        boolean hasBody() {
            return !blocks.isEmpty();
        }

        String text() {
            var body = blocks.stream()
                    .map(block -> String.join("\n", block.lines()))
                    .filter(text -> !text.isBlank())
                    .collect(Collectors.joining("\n"));
            if (headingLine.isBlank()) {
                return body;
            }
            return body.isBlank() ? headingLine : headingLine + "\n" + body;
        }
    }

    private record Unit(String text, Kind kind) {
    }
}
