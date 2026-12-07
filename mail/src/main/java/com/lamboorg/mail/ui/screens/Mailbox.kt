@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)

package com.lamboorg.mail.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AllInbox
import androidx.compose.material.icons.rounded.Archive
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AttachFile
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Contacts
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.DeleteForever
import androidx.compose.material.icons.rounded.DoneAll
import androidx.compose.material.icons.rounded.Drafts
import androidx.compose.material.icons.rounded.DriveFileMove
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Inbox
import androidx.compose.material.icons.rounded.Label
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.MarkEmailRead
import androidx.compose.material.icons.rounded.MarkEmailUnread
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Report
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Send
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Snooze
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material.icons.rounded.WbSunny
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.rememberDrawerState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lamboorg.mail.core.MailAction
import com.lamboorg.mail.data.AccountEntity
import com.lamboorg.mail.data.FolderEntity
import com.lamboorg.mail.data.FolderKind
import com.lamboorg.mail.data.SwipeAction
import com.lamboorg.mail.data.SystemFolder
import com.lamboorg.mail.data.ThreadRow
import com.lamboorg.mail.ui.MailViewModel
import com.lamboorg.mail.ui.Screen
import com.lamboorg.mail.ui.components.Avatar
import com.lamboorg.mail.ui.components.IconBtn
import com.lamboorg.mail.ui.components.parseHexColor
import com.lamboorg.mail.ui.components.shortTime
import com.lamboorg.mail.ui.theme.BrandStyle
import com.lamboorg.mail.ui.theme.L
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Calendar

fun folderIcon(id: String, kind: Int): ImageVector = when (id) {
    SystemFolder.INBOX -> Icons.Rounded.Inbox
    SystemFolder.DRAFTS -> Icons.Rounded.Drafts
    SystemFolder.SENT -> Icons.Rounded.Send
    SystemFolder.STARRED -> Icons.Rounded.Star
    SystemFolder.ARCHIVE -> Icons.Rounded.Archive
    SystemFolder.SPAM -> Icons.Rounded.Report
    SystemFolder.TRASH -> Icons.Rounded.Delete
    SystemFolder.ALL_MAIL -> Icons.Rounded.AllInbox
    SystemFolder.SCHEDULED -> Icons.Rounded.Schedule
    SystemFolder.SNOOZED -> Icons.Rounded.Snooze
    else -> if (kind == FolderKind.LABEL) Icons.Rounded.Label else Icons.Rounded.Folder
}

private enum class Filter(val label: String) { ALL("All"), UNREAD("Unread"), STARRED("Starred"), FILES("Attachments") }

@Composable
fun MailboxScreen(vm: MailViewModel) {
    val c = L.colors
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val account by vm.account.collectAsStateWithLifecycle()
    val accounts by vm.accounts.collectAsStateWithLifecycle()
    val folders by vm.folders.collectAsStateWithLifecycle()
    val folderId by vm.folderId.collectAsStateWithLifecycle()
    val threads by vm.threads.collectAsStateWithLifecycle()
    val refreshing by vm.refreshing.collectAsStateWithLifecycle()
    val selection by vm.selection.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val searchResults by vm.searchResults.collectAsStateWithLifecycle()
    val searching by vm.searching.collectAsStateWithLifecycle()

    var searchOpen by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf(Filter.ALL) }
    var accountSheet by remember { mutableStateOf(false) }
    var moveSheet by remember { mutableStateOf<Set<String>?>(null) }
    var labelSheet by remember { mutableStateOf<Set<String>?>(null) }
    var snoozeSheet by remember { mutableStateOf<Set<String>?>(null) }
    var newLabel by remember { mutableStateOf<Boolean?>(null) }

    LaunchedEffect(folderId) { filter = Filter.ALL }

    ModalNavigationDrawer(
        drawerState = drawer,
        drawerContent = {
            DrawerContent(
                vm = vm,
                account = account,
                accounts = accounts,
                folders = folders,
                current = folderId,
                onFolder = { id -> vm.selectFolder(id); searchOpen = false; vm.closeSearch(); scope.launch { drawer.close() } },
                onAccount = { id -> vm.selectAccount(id); scope.launch { drawer.close() } },
                onAddAccount = { vm.push(Screen.AddAccount); scope.launch { drawer.close() } },
                onSettings = { vm.push(Screen.Settings); scope.launch { drawer.close() } },
                onContacts = { vm.push(Screen.Contacts); scope.launch { drawer.close() } },
                onNewLabel = { folder -> newLabel = folder },
            )
        },
    ) {
        val listState = rememberLazyListState()
        val shown = remember(threads, filter) {
            when (filter) {
                Filter.ALL -> threads
                Filter.UNREAD -> threads.filter { it.unreadCount > 0 }
                Filter.STARRED -> threads.filter { it.starCount > 0 }
                Filter.FILES -> threads.filter { it.attachCount > 0 }
            }
        }
        val rows = if (searchOpen && searchResults != null) searchResults!! else shown
        val folder = folders.firstOrNull { it.id == folderId }
        val folderTitle = folder?.name ?: "Inbox"
        val unread = folder?.unread ?: threads.count { it.unreadCount > 0 }

        // Load more as the end comes near.
        LaunchedEffect(listState, threads.size) {
            snapshotFlow { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }
                .collect { last -> if (!searchOpen && threads.size >= 40 && last > threads.size - 8) vm.loadMore() }
        }
        val scrolled by remember { derivedStateOf { listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 40 } }

        Box(Modifier.fillMaxSize().background(c.page)) {
            Column(Modifier.fillMaxSize()) {
                if (selection.isNotEmpty()) {
                    SelectionBar(
                        count = selection.size,
                        folderId = folderId,
                        onClose = { vm.clearSelection() },
                        onAll = { vm.selectAll() },
                        onArchive = { vm.act(selection, MailAction.Move(SystemFolder.ARCHIVE)) },
                        onTrash = { vm.act(selection, if (folderId == SystemFolder.TRASH) MailAction.DeleteForever else MailAction.Move(SystemFolder.TRASH)) },
                        onRead = { read -> vm.act(selection, MailAction.Read(read)) },
                        onStar = { vm.act(selection, MailAction.Star(true)) },
                        onMove = { moveSheet = selection },
                        onLabel = { labelSheet = selection },
                        onSpam = { vm.act(selection, MailAction.Move(SystemFolder.SPAM)) },
                        onSnooze = { snoozeSheet = selection },
                        anyUnread = rows.any { vm.keyOf(it) in selection && it.unreadCount > 0 },
                    )
                } else {
                    TopBar(
                        searchOpen = searchOpen,
                        query = query,
                        folderTitle = folderTitle,
                        account = account,
                        onMenu = { scope.launch { drawer.open() } },
                        onSearchOpen = { searchOpen = true },
                        onQuery = { query = it; vm.search(it) },
                        onSearchClose = { searchOpen = false; query = ""; vm.closeSearch() },
                        onAccount = { accountSheet = true },
                        vm = vm,
                    )
                }
                PullToRefreshBox(
                    isRefreshing = refreshing,
                    onRefresh = { vm.refresh() },
                    modifier = Modifier.weight(1f),
                ) {
                    LazyColumn(state = listState, modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 110.dp)) {
                        if (!searchOpen) {
                            item(key = "header") {
                                Header(
                                    title = folderTitle,
                                    unread = unread,
                                    email = account?.email.orEmpty(),
                                    filter = filter,
                                    onFilter = { filter = it },
                                    canEmpty = folderId == SystemFolder.TRASH || folderId == SystemFolder.SPAM,
                                    onEmpty = { vm.emptyFolder() },
                                    needsLogin = account?.needsLogin == true,
                                    onLogin = { vm.push(Screen.AddAccount) },
                                )
                            }
                        } else if (searching) {
                            item(key = "searching") {
                                Text("Searching…", color = c.text3, fontSize = 13.sp, modifier = Modifier.padding(16.dp))
                            }
                        }
                        if (rows.isEmpty() && !refreshing) {
                            item(key = "empty") { EmptyState(if (searchOpen) "search" else folderId, filter != Filter.ALL) }
                        }
                        items(rows, key = { "${it.m.accountId}:${vm.keyOf(it)}" }) { row ->
                            val key = vm.keyOf(row)
                            ThreadItem(
                                row = row,
                                vm = vm,
                                folderId = folderId,
                                selected = key in selection,
                                selectionMode = selection.isNotEmpty(),
                                swipeRight = settings.swipeRight,
                                swipeLeft = settings.swipeLeft,
                                previews = settings.previews,
                                folders = folders,
                                onClick = { if (selection.isNotEmpty()) vm.toggleSelect(key) else vm.openThread(row) },
                                onLongClick = { vm.toggleSelect(key) },
                                onSwipe = { action ->
                                    when (action) {
                                        SwipeAction.ARCHIVE -> vm.act(listOf(key), MailAction.Move(SystemFolder.ARCHIVE))
                                        SwipeAction.TRASH -> vm.act(listOf(key), if (folderId == SystemFolder.TRASH) MailAction.DeleteForever else MailAction.Move(SystemFolder.TRASH))
                                        SwipeAction.SPAM -> vm.act(listOf(key), MailAction.Move(SystemFolder.SPAM))
                                        SwipeAction.READ -> vm.act(listOf(key), MailAction.Read(row.unreadCount > 0), undoable = false)
                                        SwipeAction.STAR -> vm.act(listOf(key), MailAction.Star(row.starCount == 0), undoable = false)
                                        SwipeAction.SNOOZE -> snoozeSheet = setOf(key)
                                        SwipeAction.NONE -> {}
                                    }
                                },
                                modifier = Modifier.animateItem(),
                            )
                        }
                    }
                }
            }

            // Compose button: big pill that shrinks to a circle while scrolling.
            AnimatedVisibility(
                visible = selection.isEmpty(),
                enter = fadeIn(), exit = fadeOut(),
                modifier = Modifier.align(Alignment.BottomEnd).navigationBarsPadding().padding(20.dp),
            ) {
                ComposeFab(expanded = !scrolled) { vm.compose() }
            }
        }
    }

    if (accountSheet) {
        AccountSheet(vm, accounts, account, onDismiss = { accountSheet = false })
    }
    moveSheet?.let { keys ->
        PickFolderSheet(
            title = "Move to",
            folders = folders.filter { (it.kind == FolderKind.FOLDER || it.id in MOVE_TARGETS) && it.id != folderId },
            selected = emptySet(),
            onPick = { f -> vm.act(keys, MailAction.Move(f.id)); moveSheet = null },
            onDismiss = { moveSheet = null },
        )
    }
    labelSheet?.let { keys ->
        val labels = folders.filter { it.kind == FolderKind.LABEL }
        val inLabels = threads.filter { vm.keyOf(it) in keys }.flatMap { it.m.labels.trim(',').split(',') }.toSet()
        PickFolderSheet(
            title = "Label as",
            folders = labels,
            selected = inLabels,
            emptyText = "No labels yet. Create one from the side menu.",
            onPick = { f -> vm.act(keys, MailAction.Label(f.id, f.id !in inLabels), undoable = false); labelSheet = null },
            onDismiss = { labelSheet = null },
        )
    }
    snoozeSheet?.let { keys ->
        SnoozeSheet(onPick = { until -> vm.act(keys, MailAction.Snooze(until)); snoozeSheet = null }, onDismiss = { snoozeSheet = null })
    }
    newLabel?.let { folder ->
        NewLabelDialog(folder = folder, onCreate = { name, color -> vm.createLabel(name, color, folder); newLabel = null }, onDismiss = { newLabel = null })
    }
}

private val MOVE_TARGETS = setOf(SystemFolder.INBOX, SystemFolder.ARCHIVE, SystemFolder.SPAM, SystemFolder.TRASH)

@Composable
private fun TopBar(
    searchOpen: Boolean,
    query: String,
    folderTitle: String,
    account: AccountEntity?,
    onMenu: () -> Unit,
    onSearchOpen: () -> Unit,
    onQuery: (String) -> Unit,
    onSearchClose: () -> Unit,
    onAccount: () -> Unit,
    vm: MailViewModel,
) {
    val c = L.colors
    val focus = remember { FocusRequester() }
    Row(
        Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (searchOpen) IconBtn(Icons.Rounded.ArrowBack, "Close search", onSearchClose, tint = c.text)
        else IconBtn(Icons.Rounded.Menu, "Folders", onMenu, tint = c.text)
        Row(
            Modifier
                .weight(1f)
                .height(46.dp)
                .clip(RoundedCornerShape(23.dp))
                .background(c.sunken)
                .clickable(enabled = !searchOpen) { onSearchOpen() }
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Rounded.Search, null, tint = c.text3, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(10.dp))
            if (searchOpen) {
                LaunchedEffect(Unit) { focus.requestFocus() }
                BasicTextField(
                    value = query,
                    onValueChange = onQuery,
                    singleLine = true,
                    textStyle = TextStyle(color = c.text, fontSize = 15.sp, fontFamily = com.lamboorg.mail.ui.theme.Inter),
                    cursorBrush = SolidColor(c.text),
                    modifier = Modifier.weight(1f).focusRequester(focus),
                    decorationBox = { inner ->
                        if (query.isEmpty()) Text("Search all mail", color = c.text3, fontSize = 15.sp)
                        inner()
                    },
                )
                if (query.isNotEmpty()) IconBtn(Icons.Rounded.Close, "Clear", { onQuery("") }, size = 32.dp)
            } else {
                Text("Search in $folderTitle", color = c.text3, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            }
        }
        Spacer(Modifier.width(6.dp))
        if (account != null && !searchOpen) {
            Box(
                Modifier.size(40.dp).clip(CircleShape).clickable(onClick = onAccount),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier.size(34.dp).clip(CircleShape).background(Color(account.color)),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(account.name.take(1).uppercase().ifBlank { account.email.take(1).uppercase() }, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                }
            }
        }
    }
}

@Composable
private fun Header(
    title: String,
    unread: Int,
    email: String,
    filter: Filter,
    onFilter: (Filter) -> Unit,
    canEmpty: Boolean,
    onEmpty: () -> Unit,
    needsLogin: Boolean,
    onLogin: () -> Unit,
) {
    val c = L.colors
    Column(Modifier.fillMaxWidth().padding(start = 20.dp, end = 16.dp, top = 6.dp, bottom = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, color = c.text, fontSize = 30.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.5).sp)
            if (unread > 0) {
                Spacer(Modifier.width(10.dp))
                Text(
                    if (unread > 999) "999+" else "$unread",
                    color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.clip(RoundedCornerShape(50)).background(c.unread).padding(horizontal = 9.dp, vertical = 3.dp),
                )
            }
            Spacer(Modifier.weight(1f))
            if (canEmpty) {
                Text(
                    "Empty", color = c.danger, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.clip(RoundedCornerShape(10.dp)).clickable(onClick = onEmpty).padding(horizontal = 10.dp, vertical = 6.dp),
                )
            }
        }
        Text(email, color = c.text3, fontSize = 13.sp, modifier = Modifier.padding(top = 2.dp))
        if (needsLogin) {
            Row(
                Modifier.padding(top = 10.dp).fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(c.warnBg).clickable(onClick = onLogin).padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Rounded.Lock, null, tint = c.warnFg, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Signed out by Proton. Tap to sign in again.", color = c.warnFg, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            }
        }
        LazyRow(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(Filter.entries.toList()) { f ->
                val on = f == filter
                Text(
                    f.label,
                    color = if (on) c.onAccent else c.text2,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(if (on) c.accent else Color.Transparent)
                        .border(1.dp, if (on) c.accent else c.borderStrong, RoundedCornerShape(50))
                        .clickable { onFilter(if (on) Filter.ALL else f) }
                        .padding(horizontal = 14.dp, vertical = 7.dp),
                )
            }
        }
    }
}

@Composable
private fun EmptyState(folderId: String, filtered: Boolean) {
    val c = L.colors
    val (icon, title, sub) = when {
        folderId == "search" -> Triple(Icons.Rounded.Search, "Nothing found", "Try another word, a name or an address.")
        filtered -> Triple(Icons.Rounded.DoneAll, "Nothing matches", "Clear the filter to see everything here.")
        folderId == SystemFolder.INBOX -> Triple(Icons.Rounded.WbSunny, "You're all caught up", "Nothing new. Enjoy the quiet.")
        folderId == SystemFolder.SPAM -> Triple(Icons.Rounded.DoneAll, "No spam", "Proton is keeping the junk out.")
        folderId == SystemFolder.TRASH -> Triple(Icons.Rounded.Delete, "Trash is empty", "")
        folderId == SystemFolder.DRAFTS -> Triple(Icons.Rounded.Edit, "No drafts", "Unfinished messages show up here.")
        else -> Triple(Icons.Rounded.Inbox, "Nothing here", "")
    }
    Column(Modifier.fillMaxWidth().padding(top = 80.dp, start = 32.dp, end = 32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier.size(84.dp).clip(CircleShape).background(
                Brush.linearGradient(listOf(c.sunken, c.selected)),
            ),
            contentAlignment = Alignment.Center,
        ) { Icon(icon, null, tint = c.text2, modifier = Modifier.size(38.dp)) }
        Spacer(Modifier.height(18.dp))
        Text(title, color = c.text, fontSize = 19.sp, fontWeight = FontWeight.SemiBold)
        if (sub.isNotEmpty()) Text(sub, color = c.text3, fontSize = 14.sp, modifier = Modifier.padding(top = 6.dp))
    }
}

@Composable
private fun ThreadItem(
    row: ThreadRow,
    vm: MailViewModel,
    folderId: String,
    selected: Boolean,
    selectionMode: Boolean,
    swipeRight: SwipeAction,
    swipeLeft: SwipeAction,
    previews: Boolean,
    folders: List<FolderEntity>,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onSwipe: (SwipeAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = L.colors
    val m = row.m
    val unread = row.unreadCount > 0
    val removes = { a: SwipeAction -> a == SwipeAction.ARCHIVE || a == SwipeAction.TRASH || a == SwipeAction.SPAM || a == SwipeAction.SNOOZE }
    val state = rememberSwipeToDismissBoxState(
        confirmValueChange = { v ->
            when (v) {
                SwipeToDismissBoxValue.StartToEnd -> { onSwipe(swipeRight); removes(swipeRight) && swipeRight != SwipeAction.SNOOZE }
                SwipeToDismissBoxValue.EndToStart -> { onSwipe(swipeLeft); removes(swipeLeft) && swipeLeft != SwipeAction.SNOOZE }
                else -> false
            }
        },
        positionalThreshold = { it * 0.32f },
    )
    // If the row is still here after a swipe (server said no, or undo), bring it back.
    LaunchedEffect(state.currentValue) {
        if (state.currentValue != SwipeToDismissBoxValue.Settled) {
            delay(1500)
            state.snapTo(SwipeToDismissBoxValue.Settled)
        }
    }
    SwipeToDismissBox(
        state = state,
        enableDismissFromStartToEnd = swipeRight != SwipeAction.NONE && !selectionMode,
        enableDismissFromEndToStart = swipeLeft != SwipeAction.NONE && !selectionMode,
        modifier = modifier,
        backgroundContent = {
            val dir = state.dismissDirection
            if (dir != SwipeToDismissBoxValue.Settled) {
                val action = if (dir == SwipeToDismissBoxValue.StartToEnd) swipeRight else swipeLeft
                val (bg, icon, label) = swipeVisual(action, row, folderId)
                val color by animateColorAsState(if (state.targetValue != SwipeToDismissBoxValue.Settled) bg else bg.copy(alpha = 0.75f), label = "swipe")
                Row(
                    Modifier.fillMaxSize().background(color).padding(horizontal = 24.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = if (dir == SwipeToDismissBoxValue.StartToEnd) Arrangement.Start else Arrangement.End,
                ) {
                    Icon(icon, null, tint = Color.White, modifier = Modifier.size(24.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(label, color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                }
            }
        },
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .background(if (selected) c.selected else c.page)
                .combinedClickable(onClick = onClick, onLongClick = onLongClick)
                .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 12.dp),
            verticalAlignment = Alignment.Top,
        ) {
            val isSentFolder = folderId == SystemFolder.SENT || folderId == SystemFolder.DRAFTS || folderId == SystemFolder.SCHEDULED
            val firstTo = com.lamboorg.mail.core.parseAddresses(m.toList).firstOrNull()
            val who = if (isSentFolder && firstTo != null) firstTo else com.lamboorg.mail.core.MailAddress(m.fromName, m.fromAddress)
            Box(Modifier.clickable(onClick = onLongClick)) {
                Avatar(who.name, who.address, vm.images, size = 44.dp, selected = selected)
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val senders = row.senders?.split('|')?.map { it.ifBlank { "" } }?.filter { it.isNotBlank() }?.distinct().orEmpty()
                    val name = when {
                        isSentFolder -> "To " + (com.lamboorg.mail.core.parseAddresses(m.toList).joinToString(", ") { it.firstName }.ifBlank { "(no recipient)" })
                        senders.size > 1 -> senders.take(3).joinToString(", ") { it.substringBefore(' ') }
                        else -> m.fromName.ifBlank { m.fromAddress }
                    }
                    Text(
                        name,
                        color = c.text,
                        fontSize = 15.sp,
                        fontWeight = if (unread) FontWeight.Bold else FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (row.count > 1) {
                        Spacer(Modifier.width(6.dp))
                        Text(
                            "${row.count}", color = c.text2, fontSize = 11.sp, fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.clip(RoundedCornerShape(6.dp)).border(1.dp, c.borderStrong, RoundedCornerShape(6.dp)).padding(horizontal = 5.dp, vertical = 1.dp),
                        )
                    }
                    if (m.isDraft) {
                        Spacer(Modifier.width(6.dp))
                        Text("Draft", color = c.danger, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                    Spacer(Modifier.weight(1f))
                    if (row.attachCount > 0) Icon(Icons.Rounded.AttachFile, "Attachments", tint = c.text3, modifier = Modifier.size(15.dp).padding(end = 2.dp))
                    if (unread) {
                        Box(Modifier.padding(start = 4.dp, end = 5.dp).size(7.dp).clip(CircleShape).background(c.unread))
                    }
                    Text(
                        shortTime(row.maxTime),
                        color = if (unread) c.unread else c.text3,
                        fontSize = 12.sp,
                        fontWeight = if (unread) FontWeight.SemiBold else FontWeight.Normal,
                    )
                }
                Spacer(Modifier.height(2.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (MailViewModel.isE2E(m)) {
                        Icon(Icons.Rounded.Lock, "End-to-end encrypted", tint = c.lockProton, modifier = Modifier.size(13.dp))
                        Spacer(Modifier.width(4.dp))
                    }
                    Text(
                        m.subject.ifBlank { "(no subject)" },
                        color = if (unread) c.text else c.text2,
                        fontSize = 14.sp,
                        fontWeight = if (unread) FontWeight.SemiBold else FontWeight.Normal,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    val starred = row.starCount > 0
                    Icon(
                        if (starred) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                        if (starred) "Unstar" else "Star",
                        tint = if (starred) c.star else c.text3.copy(alpha = 0.5f),
                        modifier = Modifier.size(28.dp).clip(CircleShape).clickable {
                            vm.act(listOf(vm.keyOf(row)), MailAction.Star(!starred), undoable = false)
                        }.padding(4.dp),
                    )
                }
                if (previews && !m.snippet.isNullOrBlank()) {
                    Text(
                        m.snippet!!,
                        color = c.text3,
                        fontSize = 13.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                val labels = remember(m.labels, folders) {
                    val set = m.labels.trim(',').split(',').toSet()
                    folders.filter { it.kind == FolderKind.LABEL && it.id in set }
                }
                if (labels.isNotEmpty()) {
                    FlowRow(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        for (l in labels.take(4)) LabelChip(l)
                    }
                }
                if (m.snoozeUntil > 0 && folderId == SystemFolder.SNOOZED) {
                    Text("Back ${shortTime(m.snoozeUntil)}", color = c.swipeSnooze, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 4.dp))
                }
            }
        }
    }
}

@Composable
fun LabelChip(l: FolderEntity) {
    val c = L.colors
    val col = parseHexColor(l.color, c.text3)
    Text(
        l.name,
        color = col,
        fontSize = 11.sp,
        fontWeight = FontWeight.SemiBold,
        maxLines = 1,
        modifier = Modifier.clip(RoundedCornerShape(6.dp)).background(col.copy(alpha = 0.14f)).padding(horizontal = 7.dp, vertical = 2.dp),
    )
}

private data class SwipeVisual(val bg: Color, val icon: ImageVector, val label: String)

@Composable
private fun swipeVisual(a: SwipeAction, row: ThreadRow, folderId: String): SwipeVisual {
    val c = L.colors
    return when (a) {
        SwipeAction.ARCHIVE -> SwipeVisual(c.swipeArchive, Icons.Rounded.Archive, "Archive")
        SwipeAction.TRASH -> if (folderId == SystemFolder.TRASH) SwipeVisual(c.swipeTrash, Icons.Rounded.DeleteForever, "Delete") else SwipeVisual(c.swipeTrash, Icons.Rounded.Delete, "Trash")
        SwipeAction.READ -> if (row.unreadCount > 0) SwipeVisual(c.swipeRead, Icons.Rounded.MarkEmailRead, "Read") else SwipeVisual(c.swipeRead, Icons.Rounded.MarkEmailUnread, "Unread")
        SwipeAction.STAR -> SwipeVisual(c.swipeStar, Icons.Rounded.Star, if (row.starCount > 0) "Unstar" else "Star")
        SwipeAction.SPAM -> SwipeVisual(c.warnFg, Icons.Rounded.Report, "Spam")
        SwipeAction.SNOOZE -> SwipeVisual(c.swipeSnooze, Icons.Rounded.Snooze, "Later")
        SwipeAction.NONE -> SwipeVisual(c.sunken, Icons.Rounded.Close, "")
    }
}

@Composable
private fun SelectionBar(
    count: Int,
    folderId: String,
    onClose: () -> Unit,
    onAll: () -> Unit,
    onArchive: () -> Unit,
    onTrash: () -> Unit,
    onRead: (Boolean) -> Unit,
    onStar: () -> Unit,
    onMove: () -> Unit,
    onLabel: () -> Unit,
    onSpam: () -> Unit,
    onSnooze: () -> Unit,
    anyUnread: Boolean,
) {
    val c = L.colors
    var menu by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().background(c.chrome).statusBarsPadding().padding(horizontal = 6.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconBtn(Icons.Rounded.Close, "Cancel", onClose, tint = c.text)
        Text("$count", color = c.text, fontSize = 18.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 4.dp).weight(1f))
        if (folderId != SystemFolder.ARCHIVE) IconBtn(Icons.Rounded.Archive, "Archive", onArchive, tint = c.text)
        IconBtn(if (folderId == SystemFolder.TRASH) Icons.Rounded.DeleteForever else Icons.Rounded.Delete, "Trash", onTrash, tint = c.text)
        IconBtn(if (anyUnread) Icons.Rounded.MarkEmailRead else Icons.Rounded.MarkEmailUnread, if (anyUnread) "Mark read" else "Mark unread", { onRead(anyUnread) }, tint = c.text)
        Box {
            IconBtn(Icons.Rounded.MoreVert, "More", { menu = true }, tint = c.text)
            DropdownMenu(menu, onDismissRequest = { menu = false }, containerColor = c.surface) {
                DropdownMenuItem(text = { Text("Select all") }, onClick = { menu = false; onAll() }, leadingIcon = { Icon(Icons.Rounded.DoneAll, null) })
                DropdownMenuItem(text = { Text("Star") }, onClick = { menu = false; onStar() }, leadingIcon = { Icon(Icons.Rounded.Star, null) })
                DropdownMenuItem(text = { Text("Move to…") }, onClick = { menu = false; onMove() }, leadingIcon = { Icon(Icons.Rounded.DriveFileMove, null) })
                DropdownMenuItem(text = { Text("Label as…") }, onClick = { menu = false; onLabel() }, leadingIcon = { Icon(Icons.Rounded.Label, null) })
                DropdownMenuItem(text = { Text("Snooze") }, onClick = { menu = false; onSnooze() }, leadingIcon = { Icon(Icons.Rounded.Snooze, null) })
                if (folderId != SystemFolder.SPAM) DropdownMenuItem(text = { Text("Spam") }, onClick = { menu = false; onSpam() }, leadingIcon = { Icon(Icons.Rounded.Report, null) })
            }
        }
    }
}

@Composable
private fun ComposeFab(expanded: Boolean, onClick: () -> Unit) {
    val c = L.colors
    Row(
        Modifier
            .shadow(14.dp, RoundedCornerShape(20.dp), ambientColor = Color.Black, spotColor = Color.Black)
            .clip(RoundedCornerShape(20.dp))
            .background(c.accent)
            .background(
                Brush.verticalGradient(
                    0f to Color.White.copy(alpha = if (c.isDark) 0.30f else 0.14f),
                    0.5f to Color.Transparent,
                ),
            )
            .clickable(onClick = onClick)
            .padding(horizontal = if (expanded) 20.dp else 18.dp, vertical = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Rounded.Edit, "Compose", tint = c.onAccent, modifier = Modifier.size(22.dp))
        AnimatedVisibility(expanded) {
            Text("Compose", color = c.onAccent, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, modifier = Modifier.padding(start = 10.dp))
        }
    }
}

// ---- drawer ------------------------------------------------------------------------------------

@Composable
private fun DrawerContent(
    vm: MailViewModel,
    account: AccountEntity?,
    accounts: List<AccountEntity>,
    folders: List<FolderEntity>,
    current: String,
    onFolder: (String) -> Unit,
    onAccount: (String) -> Unit,
    onAddAccount: () -> Unit,
    onSettings: () -> Unit,
    onContacts: () -> Unit,
    onNewLabel: (Boolean) -> Unit,
) {
    val c = L.colors
    var showAccounts by remember { mutableStateOf(false) }
    ModalDrawerSheet(drawerContainerColor = c.chrome, drawerShape = RoundedCornerShape(topEnd = 24.dp, bottomEnd = 24.dp)) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).statusBarsPadding().padding(bottom = 24.dp)) {
            Text("LAMBOORG MAIL", style = BrandStyle, color = c.text, modifier = Modifier.padding(start = 24.dp, top = 18.dp, bottom = 14.dp))
            if (account != null) {
                Row(
                    Modifier
                        .padding(horizontal = 12.dp)
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(c.surface)
                        .clickable { showAccounts = !showAccounts }
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AccountDot(account, 38)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(account.name, color = c.text, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(account.email, color = c.text3, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Text(if (showAccounts) "▲" else "▼", color = c.text3, fontSize = 11.sp)
                }
                AnimatedVisibility(showAccounts) {
                    Column(Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                        for (a in accounts.filter { it.id != account.id }) {
                            val unread by vm.repo.unreadInbox(a.id).collectAsState(0)
                            Row(
                                Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { onAccount(a.id); showAccounts = false }.padding(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                AccountDot(a, 30)
                                Spacer(Modifier.width(12.dp))
                                Text(a.email, color = c.text, fontSize = 14.sp, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                if (unread > 0) Text("$unread", color = c.unread, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                        Row(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(onClick = onAddAccount).padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(Modifier.size(30.dp).clip(CircleShape).background(c.btnBg), contentAlignment = Alignment.Center) {
                                Icon(Icons.Rounded.Add, null, tint = c.text, modifier = Modifier.size(18.dp))
                            }
                            Spacer(Modifier.width(12.dp))
                            Text("Add account", color = c.text, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                        }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            val system = folders.filter { it.kind == FolderKind.SYSTEM }
            val custom = folders.filter { it.kind == FolderKind.FOLDER }
            val labels = folders.filter { it.kind == FolderKind.LABEL }
            for (f in system) DrawerItem(f, current == f.id, showCount = f.id in COUNTED) { onFolder(f.id) }
            DrawerSection("Folders") { onNewLabel(true) }
            for (f in custom) DrawerItem(f, current == f.id, showCount = true) { onFolder(f.id) }
            DrawerSection("Labels") { onNewLabel(false) }
            for (f in labels) DrawerItem(f, current == f.id, showCount = true) { onFolder(f.id) }
            Spacer(Modifier.height(12.dp))
            Box(Modifier.padding(horizontal = 24.dp).fillMaxWidth().height(1.dp).background(c.border))
            Spacer(Modifier.height(8.dp))
            DrawerAction(Icons.Rounded.Contacts, "Contacts", onContacts)
            DrawerAction(Icons.Rounded.Settings, "Settings", onSettings)
        }
    }
}

private val COUNTED = setOf(SystemFolder.INBOX, SystemFolder.DRAFTS, SystemFolder.SPAM, SystemFolder.SCHEDULED, SystemFolder.SNOOZED, SystemFolder.STARRED)

@Composable
fun AccountDot(a: AccountEntity, size: Int) {
    Box(Modifier.size(size.dp).clip(CircleShape).background(Color(a.color)), contentAlignment = Alignment.Center) {
        Text(a.name.take(1).uppercase().ifBlank { a.email.take(1).uppercase() }, color = Color.White, fontWeight = FontWeight.Bold, fontSize = (size * 0.42f).sp)
    }
}

@Composable
private fun DrawerItem(f: FolderEntity, selected: Boolean, showCount: Boolean, onClick: () -> Unit) {
    val c = L.colors
    val tint = if (f.kind == FolderKind.SYSTEM) (if (selected) c.text else c.text2) else parseHexColor(f.color, c.text2)
    Row(
        Modifier
            .padding(horizontal = 12.dp, vertical = 1.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(if (selected) c.surface else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(folderIcon(f.id, f.kind), null, tint = tint, modifier = Modifier.size(21.dp))
        Spacer(Modifier.width(16.dp))
        Text(
            f.name, color = c.text, fontSize = 15.sp,
            fontWeight = if (selected || (f.unread > 0 && showCount)) FontWeight.SemiBold else FontWeight.Normal,
            modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        val n = if (f.id == SystemFolder.DRAFTS || f.id == SystemFolder.SCHEDULED) f.total else f.unread
        if (showCount && n > 0) {
            Text(if (n > 999) "999+" else "$n", color = if (f.id == SystemFolder.INBOX) c.unread else c.text2, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
private fun DrawerSection(title: String, onAdd: () -> Unit) {
    val c = L.colors
    Row(Modifier.fillMaxWidth().padding(start = 26.dp, end = 14.dp, top = 18.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title.uppercase(), color = c.text3, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.sp, modifier = Modifier.weight(1f))
        IconBtn(Icons.Rounded.Add, "New ${title.lowercase().removeSuffix("s")}", onAdd, size = 32.dp)
    }
}

@Composable
private fun DrawerAction(icon: ImageVector, label: String, onClick: () -> Unit) {
    val c = L.colors
    Row(
        Modifier.padding(horizontal = 12.dp).fillMaxWidth().clip(RoundedCornerShape(14.dp)).clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = c.text2, modifier = Modifier.size(21.dp))
        Spacer(Modifier.width(16.dp))
        Text(label, color = c.text, fontSize = 15.sp)
    }
}

// ---- sheets -------------------------------------------------------------------------------------

@Composable
private fun AccountSheet(vm: MailViewModel, accounts: List<AccountEntity>, current: AccountEntity?, onDismiss: () -> Unit) {
    val c = L.colors
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(), containerColor = c.surface) {
        Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 24.dp)) {
            Text("Accounts", color = c.text, fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 8.dp, bottom = 12.dp))
            for (a in accounts) {
                val unread by vm.repo.unreadInbox(a.id).collectAsState(0)
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                        .background(if (a.id == current?.id) c.sunken else Color.Transparent)
                        .clickable { vm.selectAccount(a.id); onDismiss() }
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AccountDot(a, 38)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(a.name, color = c.text, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                        Text(a.email, color = c.text3, fontSize = 13.sp)
                    }
                    if (unread > 0) Text("$unread", color = c.unread, fontWeight = FontWeight.Bold)
                }
            }
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).clickable { onDismiss(); vm.push(Screen.AddAccount) }.padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(38.dp).clip(CircleShape).background(c.btnBg), contentAlignment = Alignment.Center) { Icon(Icons.Rounded.Add, null, tint = c.text) }
                Spacer(Modifier.width(12.dp))
                Text("Add another account", color = c.text, fontWeight = FontWeight.Medium, fontSize = 15.sp)
            }
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).clickable { onDismiss(); vm.push(Screen.Settings) }.padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(38.dp).clip(CircleShape).background(c.btnBg), contentAlignment = Alignment.Center) { Icon(Icons.Rounded.Settings, null, tint = c.text) }
                Spacer(Modifier.width(12.dp))
                Text("Settings", color = c.text, fontWeight = FontWeight.Medium, fontSize = 15.sp)
            }
        }
    }
}

@Composable
fun PickFolderSheet(
    title: String,
    folders: List<FolderEntity>,
    selected: Set<String>,
    emptyText: String = "",
    onPick: (FolderEntity) -> Unit,
    onDismiss: () -> Unit,
) {
    val c = L.colors
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = c.surface) {
        Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 24.dp)) {
            Text(title, color = c.text, fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 8.dp, bottom = 8.dp))
            if (folders.isEmpty() && emptyText.isNotEmpty()) Text(emptyText, color = c.text3, modifier = Modifier.padding(8.dp))
            for (f in folders) {
                val on = f.id in selected
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { onPick(f) }.padding(horizontal = 10.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val tint = if (f.kind == FolderKind.SYSTEM) c.text2 else parseHexColor(f.color, c.text2)
                    Icon(folderIcon(f.id, f.kind), null, tint = tint, modifier = Modifier.size(21.dp))
                    Spacer(Modifier.width(14.dp))
                    Text(f.name, color = c.text, fontSize = 15.sp, modifier = Modifier.weight(1f))
                    if (on) Icon(Icons.Rounded.DoneAll, "Applied", tint = c.text, modifier = Modifier.size(18.dp))
                }
            }
        }
    }
}

@Composable
fun SnoozeSheet(onPick: (Long) -> Unit, onDismiss: () -> Unit) {
    val c = L.colors
    fun at(daysAhead: Int, hour: Int, weekday: Int? = null): Long {
        val cal = Calendar.getInstance()
        if (weekday != null) {
            do { cal.add(Calendar.DAY_OF_YEAR, 1) } while (cal.get(Calendar.DAY_OF_WEEK) != weekday)
        } else cal.add(Calendar.DAY_OF_YEAR, daysAhead)
        cal.set(Calendar.HOUR_OF_DAY, hour); cal.set(Calendar.MINUTE, 0); cal.set(Calendar.SECOND, 0)
        return cal.timeInMillis / 1000
    }
    val now = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
    val options = buildList {
        if (now < 17) add("Later today" to at(0, 18))
        add("Tomorrow morning" to at(1, 8))
        add("This weekend" to at(0, 9, Calendar.SATURDAY))
        add("Next week" to at(0, 8, Calendar.MONDAY))
    }
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = c.surface) {
        Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 24.dp)) {
            Text("Snooze until…", color = c.text, fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 8.dp, bottom = 8.dp))
            for ((label, t) in options) {
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { onPick(t) }.padding(horizontal = 10.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Rounded.Snooze, null, tint = c.swipeSnooze, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(14.dp))
                    Text(label, color = c.text, fontSize = 15.sp, modifier = Modifier.weight(1f))
                    Text(MailViewModel.formatWhen(t), color = c.text3, fontSize = 13.sp)
                }
            }
        }
    }
}

@Composable
private fun NewLabelDialog(folder: Boolean, onCreate: (String, String) -> Unit, onDismiss: () -> Unit) {
    val c = L.colors
    var name by remember { mutableStateOf("") }
    val colors = listOf("#8080FF", "#DB60D6", "#415DF0", "#179FD9", "#1DA583", "#3CBB3A", "#B4A40E", "#936D58", "#EA7665", "#E93671")
    var color by remember { mutableStateOf(colors.random()) }
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = c.surface) {
        Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 28.dp)) {
            Text(if (folder) "New folder" else "New label", color = c.text, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            com.lamboorg.mail.ui.components.PlainField(name, { name = it }, "Name", modifier = Modifier.padding(top = 8.dp))
            Row(Modifier.padding(vertical = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                for (hex in colors) {
                    val col = parseHexColor(hex, c.text)
                    Box(
                        Modifier.size(26.dp).clip(CircleShape).background(col)
                            .border(if (hex == color) 3.dp else 0.dp, c.text, CircleShape)
                            .clickable { color = hex },
                    )
                }
            }
            com.lamboorg.mail.ui.components.OledButton("Create", { onCreate(name.trim(), color) }, enabled = name.isNotBlank(), modifier = Modifier.fillMaxWidth())
        }
    }
}
