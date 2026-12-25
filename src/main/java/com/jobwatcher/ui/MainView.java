package com.jobwatcher.ui;

import com.jobwatcher.config.AppConfig.UiSettings;
import com.jobwatcher.core.PollScheduler;
import com.jobwatcher.model.StoredVacancy;

import javafx.application.Platform;
import javafx.beans.property.ReadOnlyObjectWrapper;
import javafx.collections.FXCollections;
import javafx.collections.ListChangeListener;
import javafx.collections.ObservableList;
import javafx.collections.transformation.FilteredList;
import javafx.collections.transformation.SortedList;
import javafx.geometry.Insets;
import javafx.geometry.Orientation;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.MenuButton;
import javafx.scene.control.MenuItem;
import javafx.scene.control.SelectionMode;
import javafx.scene.control.SplitPane;
import javafx.scene.control.TableCell;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableRow;
import javafx.scene.control.TableView;
import javafx.scene.control.TextArea;
import javafx.scene.control.Tooltip;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.MouseButton;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;
import javafx.util.StringConverter;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.Function;

/** Узлы JavaFX создаются в потоке приложения JavaFX. */
public final class MainView implements AutoCloseable {
    private static final String NO_CATEGORIES = "Нет категорий";
    private static final String RUN_ON_START_STATUS_PREFIX = "Обновление при старте";
    private static final DateTimeFormatter DATE_TIME = DateTimeFormatter
            .ofPattern("dd.MM.yyyy HH:mm:ss").withZone(ZoneId.systemDefault());

    private final Path configPath;
    private final Consumer<String> openUrl;
    private final Parent root;
    private final ObservableList<StoredVacancy> rows = FXCollections.observableArrayList();
    private final FilteredList<StoredVacancy> filteredRows = new FilteredList<>(rows, row -> false);
    private final SortedList<StoredVacancy> sortedRows = new SortedList<>(filteredRows);
    private final TableView<StoredVacancy> table = new TableView<>(sortedRows);
    private final TextArea log = new TextArea();
    private final Button refresh = new Button("Обновить список");
    private final MenuItem openConfig = new MenuItem("Открыть конфиг");
    private final MenuItem openData = new MenuItem("Открыть папку data");
    private final MenuButton menu = new MenuButton("☰", null, openConfig, openData);
    private final Button markViewed = new Button("Отметить просмотренными");
    private final CheckBox onlyNew = new CheckBox("Только новые");
    private final CheckBox runOnStart = new CheckBox("Обновлять при старте");
    private final CheckMenuButton categoryBox = new CheckMenuButton("Нет категорий");
    private final CheckMenuButton sourceBox = new CheckMenuButton("Нет источников");
    private final CheckMenuButton channelBox = new CheckMenuButton("Нет каналов");
    private final ComboBox<String> intervalBox = new ComboBox<>();
    private final Tooltip categoryTooltip = new Tooltip();
    private final Label status = new Label("Статус: ожидание");
    private final Label counts = new Label("Всего: 0 | Новые: 0 | Показано: 0");
    private final Label interval = new Label("Интервал: —");
    private final Label lastUpdate = new Label("Последнее обновление: —");
    private final Label nextUpdate = new Label("Следующее обновление: —");
    private final AtomicLong snapshotSequence = new AtomicLong();
    private final ExecutorService desktopExecutor = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "job-watcher-desktop");
        thread.setDaemon(true);
        return thread;
    });

    private PollScheduler scheduler;
    private Stage window;
    private Path dataDir;
    private UiSettings uiSettings = UiSettings.defaults();
    private Map<String, String> categoryLabels = Map.of();
    private boolean running;
    private volatile boolean closed;
    private boolean initialized;
    private boolean applyingSnapshot;
    private boolean runOnStartFromState;
    private boolean runOnStartPending;
    private long runOnStartRequestAfter;
    private boolean windowCentered;
    private boolean intervalEnterPressed;
    private String intervalEditorBaseline = "";
    private long newCount;

    public MainView(Path configPath, Consumer<String> openUrl) {
        this.configPath = Objects.requireNonNull(configPath).toAbsolutePath();
        this.openUrl = Objects.requireNonNull(openUrl);
        configureTable();
        configureActions();
        root = createContent();
        updatePathActions();
        updateButtons();
    }

    public Parent root() {
        return root;
    }

    public void bindWindow(Stage window) {
        Objects.requireNonNull(window);
        onFx(() -> {
            if (closed) return;
            this.window = window;
            applyWindowSize();
        });
    }

    public void bind(PollScheduler scheduler) {
        Objects.requireNonNull(scheduler);
        onFx(() -> {
            if (closed) return;
            this.scheduler = scheduler;
            updateButtons();
        });
    }

    public void update(PollScheduler.State state) {
        if (closed) return;
        long sequence = snapshotSequence.incrementAndGet();
        List<StoredVacancy> vacancies = List.copyOf(state.vacancies());
        onFx(() -> {
            if (!closed) applyState(state, vacancies, sequence);
        });
    }

    public void appendLog(String line) {
        if (closed) return;
        onFx(() -> {
            if (!closed) appendLogOnFx(Objects.requireNonNullElse(line, ""));
        });
    }

    @Override
    public void close() {
        closed = true;
        desktopExecutor.shutdownNow();
    }

    private Parent createContent() {
        FlowPane actions = flow(refresh, markViewed,
                labeled("Автообновление:", intervalBox), labeled("Уведомления:", channelBox));
        HBox actionBar = new HBox(8, actions, menu);
        actionBar.setAlignment(Pos.TOP_RIGHT);
        HBox.setHgrow(actions, Priority.ALWAYS);
        HBox categories = labeled("Категории:", categoryBox);
        // Подсказка остаётся доступной над группой, когда меню отключено.
        Tooltip.install(categories, categoryTooltip);
        HBox flags = new HBox(8, onlyNew, runOnStart);
        flags.setAlignment(Pos.CENTER_LEFT);
        FlowPane filters = flow(labeled("Источники:", sourceBox), categories, flags);
        FlowPane information = flow(counts, interval, lastUpdate, nextUpdate);

        log.setEditable(false);
        log.setPrefRowCount(8);
        VBox journal = new VBox(4, new Label("Журнал"), log);
        journal.setMinHeight(0);
        VBox.setVgrow(log, Priority.ALWAYS);
        SplitPane split = new SplitPane(table, journal);
        split.setOrientation(Orientation.VERTICAL);
        split.setDividerPositions(0.78);

        BorderPane content = new BorderPane(split, new VBox(6, actionBar, filters, information), null, status, null);
        content.setPadding(new Insets(8));
        BorderPane.setMargin(split, new Insets(8, 0, 8, 0));
        return content;
    }

    private static FlowPane flow(Node... items) {
        FlowPane pane = new FlowPane(8, 4, items);
        pane.setAlignment(Pos.CENTER_LEFT);
        return pane;
    }

    private static HBox labeled(String text, Node control) {
        Label label = new Label(text);
        label.setLabelFor(control);
        HBox group = new HBox(4, label, control);
        group.setAlignment(Pos.CENTER_LEFT);
        return group;
    }

    private void configureActions() {
        refresh.setTooltip(new Tooltip("Перечитать конфиг и выполнить внеочередной опрос выбранных источников и категорий"));
        refresh.setOnAction(event -> runSchedulerAction("Не удалось обновить вакансии", PollScheduler::refreshNow));
        menu.setAccessibleText("Меню файлов");
        menu.setOnShowing(event -> updatePathActions());
        openConfig.setOnAction(event -> openPath("notepad.exe", configPath, "Не удалось открыть конфиг"));
        openData.setOnAction(event -> openPath("explorer.exe", dataDir, "Не удалось открыть папку data"));
        markViewed.setOnAction(event -> runSchedulerAction("Не удалось отметить вакансии",
                current -> current.markViewed(dataDir, UiLogic.selectedNewKeys(table.getSelectionModel().getSelectedItems()))));

        Tooltip.install(sourceBox, new Tooltip("Показывать и опрашивать только отмеченные источники"));
        Tooltip.install(channelBox, new Tooltip("Отправлять уведомления только через отмеченные каналы"));
        categoryBox.addChangeListener(this::applyPollSelection);
        sourceBox.addChangeListener(this::applyPollSelection);
        channelBox.addChangeListener(this::applyChannelSelection);
        onlyNew.selectedProperty().addListener((property, previous, selected) -> applyFilters());
        runOnStart.setOnAction(event -> applyRunOnStart());

        intervalBox.setEditable(true);
        intervalBox.setTooltip(new Tooltip("Выберите интервал или введите, например, 30m, 1h30m, 1d или 45mi и нажмите Enter."));
        intervalBox.setConverter(new StringConverter<>() {
            @Override public String toString(String value) { return value; }

            // JavaFX автоматически фиксирует текст при потере фокуса. Применяем его только по Enter.
            @Override public String fromString(String text) { return intervalBox.getValue(); }
        });
        intervalBox.addEventFilter(KeyEvent.KEY_PRESSED, event -> {
            if (event.getCode() == KeyCode.ENTER && !intervalBox.isShowing()) {
                intervalEnterPressed = true;
                event.consume();
            }
        });
        intervalBox.addEventFilter(KeyEvent.KEY_RELEASED, event -> {
            if (event.getCode() != KeyCode.ENTER || intervalBox.isShowing()) return;
            boolean apply = intervalEnterPressed;
            intervalEnterPressed = false;
            event.consume();
            if (apply) applyIntervalText(intervalBox.getEditor().getText());
        });
        intervalBox.focusedProperty().addListener((property, previous, focused) -> {
            if (!focused) intervalEnterPressed = false;
        });
        intervalBox.valueProperty().addListener((property, previous, selected) -> {
            if (selected != null && intervalBox.getItems().contains(selected)) applyIntervalText(selected);
        });
    }

    private void configureTable() {
        TableColumn<StoredVacancy, Boolean> newColumn = column("Новое", 60, StoredVacancy::isNew);
        newColumn.setCellFactory(ignored -> textCell(value -> Boolean.TRUE.equals(value) ? "✓" : ""));
        TableColumn<StoredVacancy, Instant> dateColumn = column("Дата", 155, row -> row.vacancy().publishedAt());
        dateColumn.setComparator(UiLogic.dateComparator());
        dateColumn.setCellFactory(ignored -> textCell(MainView::formatDate));
        table.getColumns().setAll(List.of(
                newColumn,
                column("Источник", 90, row -> row.vacancy().source()),
                column("Категория", 110, row -> UiLogic.categoryLabel(row.vacancy().category(), categoryLabels)),
                column("Название", 235, row -> row.vacancy().title()),
                column("Компания", 145, row -> row.vacancy().company()),
                column("Зарплата", 128, row -> row.vacancy().salary()),
                column("Город", 120, row -> row.vacancy().city()),
                dateColumn,
                column("Запрос", 175, row -> row.vacancy().query()),
                column("Уровень", 88, row -> row.vacancy().level())));
        sortedRows.comparatorProperty().bind(table.comparatorProperty());
        newColumn.setSortType(TableColumn.SortType.DESCENDING);
        dateColumn.setSortType(TableColumn.SortType.DESCENDING);
        table.getSortOrder().setAll(List.of(newColumn, dateColumn));

        table.getSelectionModel().setSelectionMode(SelectionMode.MULTIPLE);
        table.getSelectionModel().getSelectedItems().addListener((ListChangeListener<StoredVacancy>) change -> {
            if (!applyingSnapshot) updateButtons();
        });
        table.setRowFactory(ignored -> {
            TableRow<StoredVacancy> row = new TableRow<>();
            row.setOnMouseClicked(event -> {
                if (!row.isEmpty() && event.getButton() == MouseButton.PRIMARY && event.getClickCount() == 2) {
                    openVacancy(row.getItem());
                }
            });
            return row;
        });
        table.addEventFilter(KeyEvent.KEY_PRESSED, event -> {
            if (event.getCode() == KeyCode.A && event.isShortcutDown()) {
                table.getSelectionModel().selectAll();
                event.consume();
            } else if (event.getCode() == KeyCode.ENTER) {
                var selection = table.getSelectionModel();
                int focused = table.getFocusModel().getFocusedIndex();
                if (selection.isSelected(focused)) {
                    openVacancy(table.getFocusModel().getFocusedItem());
                } else if (!selection.isEmpty()) {
                    openVacancy(selection.getSelectedItems().getFirst());
                }
                event.consume();
            }
        });
    }

    private static <T> TableColumn<StoredVacancy, T> column(String title, double width, Function<StoredVacancy, T> value) {
        TableColumn<StoredVacancy, T> column = new TableColumn<>(title);
        column.setPrefWidth(width);
        column.setCellValueFactory(cell -> new ReadOnlyObjectWrapper<>(value.apply(cell.getValue())));
        return column;
    }

    private static <T> TableCell<StoredVacancy, T> textCell(Function<T, String> format) {
        return new TableCell<>() {
            @Override
            protected void updateItem(T value, boolean empty) {
                super.updateItem(value, empty);
                setText(empty ? null : format.apply(value));
            }
        };
    }

    private void applyState(PollScheduler.State state, List<StoredVacancy> vacancies, long sequence) {
        applyingSnapshot = true;
        try {
            boolean dataDirChanged = !Objects.equals(dataDir, state.dataDir());
            Selection selected = dataDirChanged ? new Selection(Set.of(), null) : captureSelection();
            dataDir = state.dataDir();
            running = state.running();
            if (dataDirChanged) updatePathActions();
            runOnStartFromState = state.runOnStart();
            String schedulerStatus = Objects.requireNonNullElse(state.status(), "—");
            // Снимки опроса могут прийти раньше ответа на запись.
            if (!runOnStartPending || (sequence > runOnStartRequestAfter
                    && schedulerStatus.startsWith(RUN_ON_START_STATUS_PREFIX))) {
                runOnStartPending = false;
                runOnStart.setSelected(runOnStartFromState);
            }

            Set<String> previousCategories = categoryBox.getSelectedIds();
            Set<String> previousSources = sourceBox.getSelectedIds();
            categoryBox.setItems(state.categoryLabels());
            sourceBox.setItems(state.sourceLabels());
            channelBox.setItems(state.channelLabels());
            // Снимки планировщика могут отставать от действий пользователя.
            if (!initialized) {
                categoryBox.setSelectedIds(state.activeCategoryIds());
                sourceBox.setSelectedIds(state.activeSourceIds());
                channelBox.setSelectedIds(state.activeChannelIds());
            }
            boolean filterChanged = !initialized || !previousCategories.equals(categoryBox.getSelectedIds())
                    || !previousSources.equals(sourceBox.getSelectedIds());
            boolean rowsChanged = !rows.equals(vacancies);
            boolean labelsChanged = !categoryLabels.equals(state.categoryLabels());
            if (labelsChanged) categoryLabels = Map.copyOf(state.categoryLabels());
            if (filterChanged) updatePredicate();
            if (rowsChanged || labelsChanged) {
                // Пересортировать и заново отрисовать строки при изменении подписей категорий.
                rows.setAll(vacancies);
                if (labelsChanged) table.refresh();
            }
            if (rowsChanged) newCount = vacancies.stream().filter(StoredVacancy::isNew).count();
            if (rowsChanged || labelsChanged || filterChanged || dataDirChanged) restoreSelection(selected);

            applyUiSettings(state.uiSettings(), state.interval());
            status.setText("Статус: " + schedulerStatus + (state.categoryLabels().isEmpty()
                    && !schedulerStatus.contains(NO_CATEGORIES) ? " | " + NO_CATEGORIES + " для опроса" : ""));
            lastUpdate.setText("Последнее обновление: " + formatDate(state.lastUpdate()));
            interval.setText("Интервал: " + UiLogic.formatInterval(state.interval()));
            nextUpdate.setText("Следующее обновление: " + formatDate(state.nextUpdate()));
            updateCounts();
        } finally {
            applyingSnapshot = false;
            updateButtons();
        }
    }

    private void applyUiSettings(UiSettings settings, Duration effectiveInterval) {
        UiSettings previous = uiSettings;
        uiSettings = settings;
        updateIntervalEditor(settings.intervalPresets(), UiLogic.intervalEditText(effectiveInterval));
        if (previous.logMaxLines() != settings.logMaxLines()) trimLog();
        boolean resize = !initialized || previous.windowWidth() != settings.windowWidth()
                || previous.windowHeight() != settings.windowHeight();
        initialized = true;
        if (resize) applyWindowSize();
    }

    private void applyWindowSize() {
        if (window == null) return;
        window.setWidth(uiSettings.windowWidth());
        window.setHeight(uiSettings.windowHeight());
        if (initialized && !windowCentered) {
            window.centerOnScreen();
            windowCentered = true;
        }
    }

    private void updateIntervalEditor(List<String> presets, String effectiveText) {
        var editor = intervalBox.getEditor();
        String oldText = editor.getText();
        boolean dirty = !Objects.equals(oldText, intervalEditorBaseline);
        int anchor = editor.getAnchor();
        int caret = editor.getCaretPosition();
        if (!intervalBox.getItems().equals(presets)) intervalBox.getItems().setAll(presets);
        if (!Objects.equals(intervalBox.getValue(), effectiveText)) intervalBox.setValue(effectiveText);
        String nextText = dirty ? oldText : effectiveText;
        if (!Objects.equals(editor.getText(), nextText)) {
            editor.setText(nextText);
            if (dirty) editor.selectRange(anchor, caret);
        }
        if (!dirty) intervalEditorBaseline = effectiveText;
    }

    private void applyIntervalText(String text) {
        if (applyingSnapshot || !initialized || closed || scheduler == null) return;
        intervalEditorBaseline = text;
        runSchedulerAction("Не удалось изменить интервал опроса", current -> current.setIntervalText(text));
    }

    private void applyRunOnStart() {
        if (applyingSnapshot || !initialized || closed || scheduler == null || runOnStartPending) return;
        boolean selected = runOnStart.isSelected();
        if (selected == runOnStartFromState) return;
        runOnStartRequestAfter = snapshotSequence.get();
        runOnStartPending = true;
        try {
            scheduler.setRunOnStart(selected);
        } catch (RuntimeException exception) {
            runOnStartPending = false;
            runOnStart.setSelected(runOnStartFromState);
            logError("Не удалось изменить обновление при старте", exception);
        } finally {
            updateButtons();
        }
    }

    private void applyPollSelection() {
        if (applyingSnapshot || closed) return;
        applyFilters();
        runSchedulerAction("Не удалось изменить настройки опроса",
                current -> current.setActiveSelection(categoryBox.getSelectedIds(), sourceBox.getSelectedIds()));
    }

    private void applyChannelSelection() {
        if (applyingSnapshot || closed) return;
        runSchedulerAction("Не удалось изменить каналы уведомлений",
                current -> current.setActiveChannels(channelBox.getSelectedIds()));
    }

    private void applyFilters() {
        if (closed) return;
        Selection selection = captureSelection();
        applyingSnapshot = true;
        try {
            updatePredicate();
            restoreSelection(selection);
            updateCounts();
        } finally {
            applyingSnapshot = false;
            updateButtons();
        }
    }

    private void updatePredicate() {
        boolean newOnly = onlyNew.isSelected();
        Set<String> categories = Set.copyOf(categoryBox.getSelectedIds());
        Set<String> sources = Set.copyOf(sourceBox.getSelectedIds());
        filteredRows.setPredicate(row -> UiLogic.matches(row, newOnly, categories, sources));
    }

    private Selection captureSelection() {
        var model = table.getSelectionModel();
        Set<String> keys = new HashSet<>();
        model.getSelectedItems().forEach(row -> keys.add(row.vacancy().key()));
        var focus = table.getFocusModel();
        String focusedKey = model.isSelected(focus.getFocusedIndex()) ? focus.getFocusedItem().vacancy().key() : null;
        return new Selection(keys, focusedKey);
    }

    private void restoreSelection(Selection selection) {
        var model = table.getSelectionModel();
        model.clearSelection();
        int focusedIndex = -1;
        for (int i = 0; !selection.keys().isEmpty() && i < sortedRows.size(); i++) {
            String key = sortedRows.get(i).vacancy().key();
            if (selection.keys().contains(key)) model.select(i);
            if (Objects.equals(selection.focusedKey(), key)) focusedIndex = i;
        }
        if (focusedIndex >= 0) table.getFocusModel().focus(focusedIndex);
    }

    private void openVacancy(StoredVacancy row) {
        if (closed || row == null) return;
        try {
            String url = row.vacancy().url();
            if (url == null || url.isBlank()) throw new IllegalArgumentException("ссылка отсутствует");
            URI uri = URI.create(url);
            if (uri.getHost() == null || !("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))) {
                throw new IllegalArgumentException("ожидается ссылка HTTP или HTTPS");
            }
            openUrl.accept(uri.toString());
        } catch (RuntimeException exception) {
            logError("Не удалось открыть вакансию", exception);
        }
    }

    private void openPath(String executable, Path path, String message) {
        if (closed || path == null) return;
        try {
            desktopExecutor.execute(() -> {
                try {
                    new ProcessBuilder(executable, path.toAbsolutePath().toString()).start();
                } catch (IOException | RuntimeException exception) {
                    logError(message, exception);
                }
            });
        } catch (RejectedExecutionException exception) {
            if (!closed) logError(message, exception);
        }
    }

    private void runSchedulerAction(String message, Consumer<PollScheduler> action) {
        if (closed || scheduler == null) return;
        try {
            action.accept(scheduler);
        } catch (RuntimeException exception) {
            logError(message, exception);
        }
    }

    private void logError(String message, Exception exception) {
        appendLog(formatDate(Instant.now()) + " " + message + ": "
                + Objects.requireNonNullElse(exception.getMessage(), exception.getClass().getSimpleName()));
    }

    private void appendLogOnFx(String line) {
        String text = line.replace("\r\n", "\n").replace('\r', '\n');
        log.appendText(text.endsWith("\n") ? text : text + "\n");
        trimLog();
        log.positionCaret(log.getLength());
    }

    private void trimLog() {
        var paragraphs = log.getParagraphs();
        int excess = paragraphs.size() - 1 - uiSettings.logMaxLines();
        int offset = 0;
        for (int i = 0; i < excess; i++) offset += paragraphs.get(i).length() + 1;
        if (offset > 0) log.deleteText(0, offset);
    }

    private void updateCounts() {
        counts.setText("Всего: " + rows.size() + " | Новые: " + newCount + " | Показано: " + sortedRows.size());
    }

    private void updatePathActions() {
        openConfig.setDisable(!Files.isRegularFile(configPath));
        openData.setDisable(dataDir == null || !Files.isDirectory(dataDir));
    }

    private void updateButtons() {
        refresh.setDisable(scheduler == null || running);
        markViewed.setDisable(scheduler == null || dataDir == null || running
                || table.getSelectionModel().getSelectedItems().stream().noneMatch(StoredVacancy::isNew));
        runOnStart.setDisable(scheduler == null || !initialized || runOnStartPending);
        boolean categoriesEmpty = categoryBox.getItems().isEmpty();
        categoryBox.setDisable(scheduler == null || !initialized || categoriesEmpty);
        categoryTooltip.setText(categoriesEmpty ? NO_CATEGORIES + " — добавьте categories в config.local.yaml"
                : "Показывать и опрашивать только отмеченные категории");
        sourceBox.setDisable(scheduler == null || !initialized || sourceBox.getItems().isEmpty());
        channelBox.setDisable(scheduler == null || !initialized || channelBox.getItems().isEmpty());
        intervalBox.setDisable(scheduler == null || !initialized);
    }

    private static String formatDate(Instant instant) {
        return instant == null ? "—" : DATE_TIME.format(instant);
    }

    private static void onFx(Runnable action) {
        if (Platform.isFxApplicationThread()) action.run();
        else Platform.runLater(action);
    }

    private record Selection(Set<String> keys, String focusedKey) { }
}
