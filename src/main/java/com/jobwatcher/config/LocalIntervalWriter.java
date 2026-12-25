package com.jobwatcher.config;

import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.error.Mark;
import org.yaml.snakeyaml.error.YAMLException;
import org.yaml.snakeyaml.events.CollectionStartEvent;
import org.yaml.snakeyaml.events.DocumentEndEvent;
import org.yaml.snakeyaml.events.Event;
import org.yaml.snakeyaml.events.MappingStartEvent;
import org.yaml.snakeyaml.events.NodeEvent;
import org.yaml.snakeyaml.events.ScalarEvent;

import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.HashSet;
import java.util.regex.Pattern;

public final class LocalIntervalWriter {
    private static final String INTERVAL = "interval";
    private static final String BOM = "\uFEFF";
    private static final Pattern LINE_BREAK = Pattern.compile("\\r\\n|[\\r\\n\\u0085\\u2028\\u2029]");
    private static final Pattern WHITESPACE = Pattern.compile("\\p{javaWhitespace}+");

    private LocalIntervalWriter() { }

    public static void write(Path mainConfig, String interval) throws IOException {
        if (!ConfigLoader.isYaml(mainConfig)) throw new IOException("Интервал можно сохранить только для YAML-конфига");
        if (interval == null) throw new IOException("Некорректный интервал");
        String value = WHITESPACE.matcher(interval.strip()).replaceAll(" ");
        try {
            ConfigLoader.parseInterval(value, null);
        } catch (IllegalArgumentException ex) {
            throw new IOException("Некорректный интервал");
        }

        Path local = ConfigLoader.localConfigPath(mainConfig).toAbsolutePath();
        if (Files.isSymbolicLink(local)) throw new IOException("Локальный YAML-конфиг является символической ссылкой");
        String original;
        try {
            original = Files.readString(local, StandardCharsets.UTF_8);
        } catch (NoSuchFileException ex) {
            original = "";
        }
        String updated = update(original, value);
        if (!original.equals(updated)) replaceAtomically(local, updated);
    }

    private static String update(String original, String value) throws IOException {
        String bom = original.startsWith(BOM) ? BOM : "";
        String text = original.substring(bom.length());
        Layout layout = inspect(text);
        ScalarEvent scalar = layout.interval();
        if (scalar != null) {
            int start = offset(text, scalar.getStartMark());
            if (isEmpty(scalar)) {
                // У пустого значения метка SnakeYAML указывает сразу за двоеточием.
                if (start == 0 || text.charAt(start - 1) != ':') throw unsupported();
                return bom + text.substring(0, start) + " " + value + text.substring(start);
            }
            String replacement = switch (scalar.getScalarStyle()) {
                case PLAIN -> value;
                case SINGLE_QUOTED -> "'" + value + "'";
                case DOUBLE_QUOTED -> "\"" + value + "\"";
                default -> throw unsupported();
            };
            return bom + text.substring(0, start) + replacement
                    + text.substring(offset(text, scalar.getEndMark()));
        }

        var breaks = LINE_BREAK.matcher(text);
        String newline = breaks.find() ? breaks.group() : "\n";
        Mark root = layout.root();
        String entry = " ".repeat(root == null ? 0 : root.getColumn()) + INTERVAL + ": " + value + newline;
        if (layout.documentEnd() != null) {
            int position = offset(text, layout.documentEnd());
            return bom + text.substring(0, position) + entry + text.substring(position);
        }
        boolean endsWithBreak = !text.isEmpty() && LINE_BREAK.matcher(text.substring(text.length() - 1)).matches();
        if (!endsWithBreak && layout.blockAtEof()) {
            // Перевод строки в конце файла изменил бы значение последнего блочного скаляра.
            int position = offset(text, root) - root.getColumn();
            return bom + text.substring(0, position) + entry + text.substring(position);
        }
        return bom + text + (text.isEmpty() || endsWithBreak ? "" : newline) + entry;
    }

    private static Layout inspect(String text) throws IOException {
        var options = new LoaderOptions();
        options.setCodePointLimit(1_048_576);
        int documents = 0;
        int depth = 0;
        String key = null;
        var keys = new HashSet<String>();
        Mark root = null;
        Mark documentEnd = null;
        ScalarEvent interval = null;
        Mark blockEnd = null;
        try {
            for (Event event : new Yaml(options).parse(new StringReader(text))) {
                if (event.is(Event.ID.DocumentStart) && ++documents > 1) throw unsupported();
                if (event instanceof DocumentEndEvent end && end.getExplicit()) documentEnd = end.getStartMark();
                if (event.is(Event.ID.Alias) || event instanceof NodeEvent node && node.getAnchor() != null) {
                    throw unsupported();
                }
                if (event instanceof CollectionStartEvent collection) {
                    if (collection.getTag() != null || depth == 64) throw unsupported();
                    if (depth == 0) {
                        if (!(collection instanceof MappingStartEvent) || collection.isFlow()) throw unsupported();
                        root = collection.getStartMark();
                    } else if (depth == 1) {
                        if (key == null || INTERVAL.equals(key)) throw unsupported();
                        key = null;
                    }
                    depth++;
                } else if (event.is(Event.ID.MappingEnd) || event.is(Event.ID.SequenceEnd)) {
                    depth--;
                } else if (event instanceof ScalarEvent scalar) {
                    if (scalar.getTag() != null) throw unsupported();
                    if (depth == 0 && !isEmpty(scalar)) throw unsupported();
                    if (depth == 1) {
                        if (key == null) {
                            key = scalar.getValue();
                            if (!keys.add(key)) throw unsupported();
                        } else {
                            if (INTERVAL.equals(key)) {
                                if (scalar.getStartMark().getLine() != scalar.getEndMark().getLine()) {
                                    throw unsupported();
                                }
                                interval = scalar;
                            }
                            key = null;
                        }
                    }
                    if (scalar.isLiteral() || scalar.isFolded()) {
                        blockEnd = scalar.getEndMark();
                    }
                }
            }
        } catch (YAMLException | IllegalArgumentException ex) {
            // Ошибка парсера может содержать текст файла, включая секреты.
            throw unsupported();
        }
        return new Layout(root, documentEnd, interval, blockEnd != null && offset(text, blockEnd) == text.length());
    }

    private static boolean isEmpty(ScalarEvent scalar) {
        return scalar.getStartMark().getIndex() == scalar.getEndMark().getIndex();
    }

    private static int offset(String text, Mark mark) {
        // SnakeYAML считает кодовые точки, String — единицы UTF-16.
        return text.offsetByCodePoints(0, mark.getIndex());
    }

    private static IOException unsupported() {
        return new IOException("Не удалось обновить interval: проверьте синтаксис и структуру локального YAML-конфига");
    }

    private static void replaceAtomically(Path local, String contents) throws IOException {
        Path temp = Files.createTempFile(local.getParent(), ".job-watcher-", ".tmp");
        try {
            Files.writeString(temp, contents, StandardCharsets.UTF_8);
            Files.move(temp, local, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException | RuntimeException ex) {
            try {
                Files.deleteIfExists(temp);
            } catch (IOException cleanup) {
                ex.addSuppressed(cleanup);
            }
            throw ex;
        }
    }

    private record Layout(Mark root, Mark documentEnd, ScalarEvent interval, boolean blockAtEof) { }
}
