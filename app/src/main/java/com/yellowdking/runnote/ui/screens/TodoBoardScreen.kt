package com.yellowdking.runnote.ui.screens

import android.Manifest
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.CheckBox
import androidx.compose.material.icons.rounded.CheckBoxOutlineBlank
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.yellowdking.runnote.core.todo.TodoAggregator
import com.yellowdking.runnote.core.todo.TodoItemEntry
import com.yellowdking.runnote.ui.theme.RunNoteRadii
import com.yellowdking.runnote.ui.theme.RunNoteTheme
import java.time.LocalDate
import java.time.LocalTime
import java.time.YearMonth
import java.util.Locale

private val WEEKDAY_LABELS: List<String> = listOf("一", "二", "三", "四", "五", "六", "日")

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TodoBoardScreen(
    todos: List<TodoItemEntry>,
    snackbarHostState: SnackbarHostState = remember { SnackbarHostState() },
    onBack: () -> Unit,
    onQuickAddTodo: (text: String, dueAt: String) -> Unit,
    onToggleTodo: (TodoItemEntry, Boolean) -> Unit,
    onUpdateTodoDue: (TodoItemEntry, String) -> Unit,
    onOpenNote: (String) -> Unit,
) {
    BackHandler(onBack = onBack)

    val colors = RunNoteTheme.colors
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current

    val notificationPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { _ -> }

    fun ensureNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                runCatching { notificationPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) }
            }
        }
    }

    var selectedFilter by rememberSaveable { mutableStateOf(TodoAggregator.FILTER_PENDING) }
    var quickInput by rememberSaveable { mutableStateOf("") }
    var quickDueAt by rememberSaveable { mutableStateOf("") }

    val todayDate = remember { LocalDate.now() }
    var displayedYear by rememberSaveable { mutableStateOf(todayDate.year) }
    var displayedMonthValue by rememberSaveable { mutableStateOf(todayDate.monthValue) }
    var selectedDateIso by rememberSaveable { mutableStateOf(todayDate.toString()) }

    val displayedMonth = remember(displayedYear, displayedMonthValue) {
        YearMonth.of(displayedYear, displayedMonthValue.coerceIn(1, 12))
    }
    val selectedDate = remember(selectedDateIso) {
        runCatching { LocalDate.parse(selectedDateIso) }.getOrDefault(todayDate)
    }

    val nowMillis = System.currentTimeMillis()
    val pendingCount = remember(todos) { todos.count { !it.checked } }
    val todayCount = remember(todos, nowMillis) {
        todos.count { !it.checked && TodoAggregator.isDueToday(it, nowMillis) }
    }
    val overdueCount = remember(todos, nowMillis) {
        todos.count { TodoAggregator.isOverdue(it, nowMillis) }
    }
    val doneCount = remember(todos) { todos.count { it.checked } }

    val filteredTodos = remember(todos, selectedFilter, nowMillis) {
        TodoAggregator.filterTodos(todos, selectedFilter, nowMillis)
    }
    val todosByDate = remember(todos) {
        TodoAggregator.groupTodosByDate(todos)
    }
    val selectedDayTodos = remember(todosByDate, selectedDateIso) {
        todosByDate[selectedDateIso].orEmpty()
    }

    fun submitQuickAdd() {
        val clean = quickInput.trim()
        if (clean.isEmpty()) return
        onQuickAddTodo(clean, quickDueAt)
        quickInput = ""
        quickDueAt = ""
        focusManager.clearFocus()
    }

    Scaffold(
        containerColor = colors.bgApp,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = colors.bgApp,
                    titleContentColor = colors.textPrimary,
                ),
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "返回",
                            tint = colors.textPrimary,
                        )
                    }
                },
                title = {
                    Text(
                        text = "待办",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        softWrap = false,
                    )
                },
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .consumeWindowInsets(innerPadding)
                .imePadding(),
        ) {
            // Quick-add row
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = quickInput,
                        onValueChange = { quickInput = it },
                        placeholder = {
                            Text("新增待办…", color = colors.textMuted)
                        },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { submitQuickAdd() }),
                        shape = RoundedCornerShape(RunNoteRadii.pill),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = colors.accent,
                            unfocusedBorderColor = colors.border,
                            focusedContainerColor = colors.bgSurface,
                            unfocusedContainerColor = colors.bgSurface,
                            focusedTextColor = colors.textPrimary,
                            unfocusedTextColor = colors.textPrimary,
                            cursorColor = colors.accent,
                        ),
                        modifier = Modifier.weight(1f),
                    )

                    Surface(
                        onClick = {
                            val fallback = if (selectedFilter == TodoAggregator.FILTER_CALENDAR) {
                                selectedDate
                            } else {
                                LocalDate.now()
                            }
                            showTodoDateTimePicker(
                                context = context,
                                initialDueIso = quickDueAt,
                                fallbackDate = fallback,
                            ) { picked ->
                                ensureNotificationPermissionIfNeeded()
                                quickDueAt = picked
                            }
                        },
                        shape = RoundedCornerShape(RunNoteRadii.pill),
                        color = if (quickDueAt.isNotBlank()) colors.accentSoft else colors.bgSurface,
                        border = BorderStroke(
                            1.dp,
                            if (quickDueAt.isNotBlank()) colors.accent.copy(alpha = 0.4f) else colors.border,
                        ),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Notifications,
                                contentDescription = "设提醒",
                                tint = if (quickDueAt.isNotBlank()) colors.accent else colors.textSecondary,
                                modifier = Modifier.size(15.dp),
                            )
                            Text(
                                text = if (quickDueAt.isNotBlank()) {
                                    formatTodoDueShort(quickDueAt, todayDate.year)
                                } else {
                                    "设提醒"
                                },
                                style = MaterialTheme.typography.labelMedium,
                                color = if (quickDueAt.isNotBlank()) colors.accent else colors.textSecondary,
                                maxLines = 1,
                                softWrap = false,
                            )
                            if (quickDueAt.isNotBlank()) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = "清除",
                                    tint = colors.accent,
                                    modifier = Modifier
                                        .size(14.dp)
                                        .clip(CircleShape)
                                        .clickable { quickDueAt = "" },
                                )
                            }
                        }
                    }

                    Button(
                        onClick = { submitQuickAdd() },
                        enabled = quickInput.trim().isNotEmpty(),
                        shape = RoundedCornerShape(RunNoteRadii.pill),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colors.accent,
                            contentColor = colors.onAccent,
                            disabledContainerColor = colors.bgInset,
                            disabledContentColor = colors.textMuted,
                        ),
                    ) {
                        Text(
                            text = "添加",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
            }

            // Filter & view pills: 待完成 | 今日 | 逾期 | 已完成 | 日历
            val filterOptions = listOf(
                Triple(TodoAggregator.FILTER_PENDING, "待完成", pendingCount),
                Triple(TodoAggregator.FILTER_TODAY, "今日", todayCount),
                Triple(TodoAggregator.FILTER_OVERDUE, "逾期", overdueCount),
                Triple(TodoAggregator.FILTER_DONE, "已完成", doneCount),
                Triple(TodoAggregator.FILTER_CALENDAR, "日历", 0),
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                filterOptions.forEach { (key, label, count) ->
                    val selected = selectedFilter == key
                    val isOverdueChip = key == TodoAggregator.FILTER_OVERDUE && count > 0
                    FilterChip(
                        selected = selected,
                        onClick = { selectedFilter = key },
                        leadingIcon = if (key == TodoAggregator.FILTER_CALENDAR) {
                            {
                                Icon(
                                    imageVector = Icons.Rounded.CalendarMonth,
                                    contentDescription = null,
                                    modifier = Modifier.size(15.dp),
                                    tint = if (selected) colors.accent else colors.textMuted,
                                )
                            }
                        } else null,
                        label = {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text(text = label, maxLines = 1, softWrap = false)
                                if (count > 0 && key != TodoAggregator.FILTER_CALENDAR) {
                                    Text(
                                        text = if (count > 99) "99+" else count.toString(),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = when {
                                            isOverdueChip -> colors.danger
                                            selected -> colors.accent
                                            else -> colors.textMuted
                                        },
                                        maxLines = 1,
                                        softWrap = false,
                                    )
                                }
                            }
                        },
                        shape = RoundedCornerShape(RunNoteRadii.pill),
                        colors = FilterChipDefaults.filterChipColors(
                            containerColor = colors.bgSurface,
                            labelColor = if (isOverdueChip) colors.danger else colors.textSecondary,
                            selectedContainerColor = if (isOverdueChip) {
                                colors.danger.copy(alpha = 0.12f)
                            } else {
                                colors.accentSoft
                            },
                            selectedLabelColor = if (isOverdueChip) colors.danger else colors.accent,
                        ),
                        border = FilterChipDefaults.filterChipBorder(
                            enabled = true,
                            selected = selected,
                            borderColor = colors.borderSubtle,
                            selectedBorderColor = if (isOverdueChip) {
                                colors.danger.copy(alpha = 0.4f)
                            } else {
                                colors.accent.copy(alpha = 0.4f)
                            },
                        ),
                    )
                }
            }

            if (selectedFilter == TodoAggregator.FILTER_CALENDAR) {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 36.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    item(key = "calendar_grid") {
                        TodoMonthCalendarCard(
                            displayedMonth = displayedMonth,
                            selectedDate = selectedDate,
                            todayDate = todayDate,
                            todosByDate = todosByDate,
                            nowMillis = nowMillis,
                            onPreviousMonth = {
                                val prev = displayedMonth.minusMonths(1)
                                displayedYear = prev.year
                                displayedMonthValue = prev.monthValue
                                selectedDateIso = if (prev == YearMonth.from(todayDate)) {
                                    todayDate.toString()
                                } else {
                                    prev.atDay(1).toString()
                                }
                            },
                            onNextMonth = {
                                val next = displayedMonth.plusMonths(1)
                                displayedYear = next.year
                                displayedMonthValue = next.monthValue
                                selectedDateIso = if (next == YearMonth.from(todayDate)) {
                                    todayDate.toString()
                                } else {
                                    next.atDay(1).toString()
                                }
                            },
                            onResetToday = {
                                val cur = LocalDate.now()
                                displayedYear = cur.year
                                displayedMonthValue = cur.monthValue
                                selectedDateIso = cur.toString()
                            },
                            onSelectDate = { picked ->
                                selectedDateIso = picked.toString()
                            },
                        )
                    }

                    item(key = "selected_day_header") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 4.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = String.format(
                                    Locale.US,
                                    "%02d月%02d日",
                                    selectedDate.monthValue,
                                    selectedDate.dayOfMonth,
                                ),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.textPrimary,
                            )
                            if (selectedDayTodos.isNotEmpty()) {
                                Text(
                                    text = "${selectedDayTodos.count { !it.checked }}/${selectedDayTodos.size}",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = colors.textMuted,
                                )
                            }
                        }
                    }

                    if (selectedDayTodos.isEmpty()) {
                        item(key = "selected_day_empty") {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 28.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = "暂无待办",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = colors.textMuted,
                                )
                            }
                        }
                    } else {
                        items(selectedDayTodos, key = { "cal:${it.id}" }) { item ->
                            TodoItemCard(
                                item = item,
                                nowMillis = nowMillis,
                                currentYear = todayDate.year,
                                onToggle = { onToggleTodo(item, !item.checked) },
                                onPickDue = {
                                    showTodoDateTimePicker(
                                        context = context,
                                        initialDueIso = item.dueAtIso,
                                        fallbackDate = selectedDate,
                                    ) { pickedIso ->
                                        ensureNotificationPermissionIfNeeded()
                                        onUpdateTodoDue(item, pickedIso)
                                    }
                                },
                                onClearDue = { onUpdateTodoDue(item, "") },
                                onOpenSourceNote = { onOpenNote(item.noteId) },
                            )
                        }
                    }
                }
            } else {
                if (filteredTodos.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(32.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "暂无待办",
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.textMuted,
                        )
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 36.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        items(filteredTodos, key = { it.id }) { item ->
                            TodoItemCard(
                                item = item,
                                nowMillis = nowMillis,
                                currentYear = todayDate.year,
                                onToggle = { onToggleTodo(item, !item.checked) },
                                onPickDue = {
                                    showTodoDateTimePicker(
                                        context = context,
                                        initialDueIso = item.dueAtIso,
                                        fallbackDate = todayDate,
                                    ) { pickedIso ->
                                        ensureNotificationPermissionIfNeeded()
                                        onUpdateTodoDue(item, pickedIso)
                                    }
                                },
                                onClearDue = { onUpdateTodoDue(item, "") },
                                onOpenSourceNote = { onOpenNote(item.noteId) },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TodoMonthCalendarCard(
    displayedMonth: YearMonth,
    selectedDate: LocalDate,
    todayDate: LocalDate,
    todosByDate: Map<String, List<TodoItemEntry>>,
    nowMillis: Long,
    onPreviousMonth: () -> Unit,
    onNextMonth: () -> Unit,
    onResetToday: () -> Unit,
    onSelectDate: (LocalDate) -> Unit,
) {
    val colors = RunNoteTheme.colors
    val firstDayOffset = remember(displayedMonth) {
        displayedMonth.atDay(1).dayOfWeek.value - 1 // Monday = 0 .. Sunday = 6
    }
    val daysInMonth = displayedMonth.lengthOfMonth()
    val totalCells = ((firstDayOffset + daysInMonth + 6) / 7) * 7
    val rowCount = totalCells / 7

    Surface(
        shape = RoundedCornerShape(RunNoteRadii.card),
        color = colors.bgSurface,
        border = BorderStroke(1.dp, colors.borderSubtle),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                TextButton(onClick = onPreviousMonth) {
                    Text(
                        text = "上月",
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.textSecondary,
                    )
                }
                Text(
                    text = String.format(
                        Locale.US,
                        "%04d年%02d月",
                        displayedMonth.year,
                        displayedMonth.monthValue,
                    ),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.textPrimary,
                    modifier = Modifier
                        .clip(RoundedCornerShape(RunNoteRadii.xs))
                        .clickable(onClick = onResetToday)
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                )
                TextButton(onClick = onNextMonth) {
                    Text(
                        text = "下月",
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.textSecondary,
                    )
                }
            }

            Row(modifier = Modifier.fillMaxWidth()) {
                WEEKDAY_LABELS.forEach { wd ->
                    Box(
                        modifier = Modifier.weight(1f),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = wd,
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.textMuted,
                        )
                    }
                }
            }

            for (row in 0 until rowCount) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    for (col in 0 until 7) {
                        val cellIdx = row * 7 + col
                        val dayNum = cellIdx - firstDayOffset + 1
                        if (dayNum !in 1..daysInMonth) {
                            Spacer(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(42.dp),
                            )
                        } else {
                            val cellDate = displayedMonth.atDay(dayNum)
                            val dateKey = cellDate.toString()
                            val dayItems = todosByDate[dateKey].orEmpty()
                            val isSelected = cellDate == selectedDate
                            val isToday = cellDate == todayDate

                            val dotColor: Color? = when {
                                dayItems.isEmpty() -> null
                                dayItems.any { TodoAggregator.isOverdue(it, nowMillis) } -> colors.danger
                                dayItems.any { !it.checked } -> if (isSelected) colors.onAccent else colors.accent
                                else -> if (isSelected) colors.onAccent.copy(alpha = 0.72f) else colors.textMuted
                            }

                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(42.dp)
                                    .clip(RoundedCornerShape(RunNoteRadii.sm))
                                    .background(
                                        when {
                                            isSelected -> colors.accent
                                            isToday -> colors.accentSoft
                                            else -> Color.Transparent
                                        }
                                    )
                                    .then(
                                        if (isToday && !isSelected) {
                                            Modifier.border(
                                                1.dp,
                                                colors.accent.copy(alpha = 0.45f),
                                                RoundedCornerShape(RunNoteRadii.sm),
                                            )
                                        } else {
                                            Modifier
                                        }
                                    )
                                    .clickable { onSelectDate(cellDate) },
                                contentAlignment = Alignment.Center,
                            ) {
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.Center,
                                ) {
                                    Text(
                                        text = dayNum.toString(),
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = if (isSelected || isToday) FontWeight.SemiBold else FontWeight.Normal,
                                        color = when {
                                            isSelected -> colors.onAccent
                                            isToday -> colors.accent
                                            else -> colors.textPrimary
                                        },
                                    )
                                    Spacer(Modifier.height(2.dp))
                                    if (dotColor != null) {
                                        Box(
                                            modifier = Modifier
                                                .size(5.dp)
                                                .clip(CircleShape)
                                                .background(dotColor),
                                        )
                                    } else {
                                        Spacer(Modifier.size(5.dp))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TodoItemCard(
    item: TodoItemEntry,
    nowMillis: Long,
    currentYear: Int,
    onToggle: () -> Unit,
    onPickDue: () -> Unit,
    onClearDue: () -> Unit,
    onOpenSourceNote: () -> Unit,
) {
    val colors = RunNoteTheme.colors
    val overdue = TodoAggregator.isOverdue(item, nowMillis)
    val dueToday = !item.checked && TodoAggregator.isDueToday(item, nowMillis)

    val dueTint = when {
        item.checked -> colors.textMuted
        overdue -> colors.danger
        dueToday -> colors.amber
        item.dueAtIso.isNotBlank() -> colors.accent
        else -> colors.textSecondary
    }

    Surface(
        shape = RoundedCornerShape(RunNoteRadii.card),
        color = colors.bgSurface,
        border = BorderStroke(
            1.dp,
            if (overdue) colors.danger.copy(alpha = 0.35f) else colors.borderSubtle,
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = if (item.checked) Icons.Rounded.CheckBox else Icons.Rounded.CheckBoxOutlineBlank,
                contentDescription = if (item.checked) "已完成" else "待完成",
                tint = if (item.checked) colors.accent else colors.textMuted,
                modifier = Modifier
                    .padding(top = 2.dp)
                    .size(22.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .clickable(onClick = onToggle),
            )

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = item.text.ifBlank { "待办" },
                    style = MaterialTheme.typography.bodyLarge.copy(
                        textDecoration = if (item.checked) TextDecoration.LineThrough else TextDecoration.None,
                    ),
                    color = if (item.checked) colors.textMuted else colors.textPrimary,
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    // Source note jump tag
                    Surface(
                        onClick = onOpenSourceNote,
                        shape = RoundedCornerShape(RunNoteRadii.pill),
                        color = colors.bgInset,
                        border = BorderStroke(1.dp, colors.borderSubtle),
                        modifier = Modifier.weight(1f, fill = false),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Description,
                                contentDescription = null,
                                tint = colors.textMuted,
                                modifier = Modifier.size(12.dp),
                            )
                            Text(
                                text = item.noteTitle,
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.textSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }

                    // Reminder / date chip
                    Surface(
                        onClick = onPickDue,
                        shape = RoundedCornerShape(RunNoteRadii.pill),
                        color = if (item.dueAtIso.isNotBlank() && !item.checked) {
                            dueTint.copy(alpha = 0.12f)
                        } else {
                            colors.bgInset
                        },
                        border = BorderStroke(
                            1.dp,
                            if (item.dueAtIso.isNotBlank() && !item.checked) {
                                dueTint.copy(alpha = 0.35f)
                            } else {
                                colors.borderSubtle
                            },
                        ),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Notifications,
                                contentDescription = null,
                                tint = dueTint,
                                modifier = Modifier.size(12.dp),
                            )
                            Text(
                                text = if (item.dueAtIso.isNotBlank()) {
                                    formatTodoDueShort(item.dueAtIso, currentYear)
                                } else {
                                    "设提醒"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = dueTint,
                                maxLines = 1,
                                softWrap = false,
                            )
                            if (item.dueAtIso.isNotBlank()) {
                                Spacer(Modifier.width(1.dp))
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = "清除",
                                    tint = dueTint,
                                    modifier = Modifier
                                        .size(13.dp)
                                        .clip(CircleShape)
                                        .clickable(onClick = onClearDue),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun formatTodoDueShort(dueAtIso: String, currentYear: Int): String {
    val trimmed = dueAtIso.trim()
    if (trimmed.length >= 10) {
        val yearPart = trimmed.substring(0, 4).toIntOrNull()
        if (yearPart == currentYear) {
            return trimmed.substring(5)
        }
    }
    return trimmed
}

private fun showTodoDateTimePicker(
    context: Context,
    initialDueIso: String = "",
    fallbackDate: LocalDate = LocalDate.now(),
    onPicked: (String) -> Unit,
) {
    val parsed = TodoAggregator.parseDueComponents(initialDueIso)
    val initDate = parsed?.first ?: fallbackDate
    val defaultNextHour = LocalTime.now().plusHours(1).withMinute(0)
    val initTime = parsed?.second ?: defaultNextHour

    DatePickerDialog(
        context,
        { _, year, monthZeroBased, dayOfMonth ->
            val pickedDate = LocalDate.of(year, monthZeroBased + 1, dayOfMonth)
            TimePickerDialog(
                context,
                { _, hourOfDay, minute ->
                    val formatted = String.format(
                        Locale.US,
                        "%04d-%02d-%02d %02d:%02d",
                        pickedDate.year,
                        pickedDate.monthValue,
                        pickedDate.dayOfMonth,
                        hourOfDay,
                        minute,
                    )
                    onPicked(formatted)
                },
                initTime.hour,
                initTime.minute,
                true,
            ).show()
        },
        initDate.year,
        initDate.monthValue - 1,
        initDate.dayOfMonth,
    ).show()
}
