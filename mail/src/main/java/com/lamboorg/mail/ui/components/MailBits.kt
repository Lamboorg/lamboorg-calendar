package com.lamboorg.mail.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AudioFile
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Event
import androidx.compose.material.icons.rounded.FolderZip
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.InsertDriveFile
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.PictureAsPdf
import androidx.compose.material.icons.rounded.PriorityHigh
import androidx.compose.material.icons.rounded.TableChart
import androidx.compose.material.icons.rounded.VideoFile
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lamboorg.mail.core.Images
import com.lamboorg.mail.core.LockInfo
import com.lamboorg.mail.ui.theme.L
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

private val avatarPalette = listOf(
    Color(0xFF6D4AFF), Color(0xFF1EA885), Color(0xFFE8643C), Color(0xFF2F80ED), Color(0xFFD6336C),
    Color(0xFFB98900), Color(0xFF0FA3B1), Color(0xFF8E44AD), Color(0xFF3F8F29), Color(0xFFC0392B),
)

fun colorFor(key: String): Color = avatarPalette[(key.lowercase().hashCode() and 0x7fffffff) % avatarPalette.size]

fun initialsOf(name: String, address: String): String {
    val n = name.trim().ifBlank { address.substringBefore('@') }
    val parts = n.split(Regex("[\\s._-]+")).filter { it.isNotEmpty() && it[0].isLetterOrDigit() }
    return when {
        parts.size >= 2 -> "${parts[0].first()}${parts[1].first()}"
        parts.size == 1 -> parts[0].take(2)
        else -> "?"
    }.uppercase()
}

/** Sender picture: the company's logo when Proton has one, otherwise colored initials. */
@Composable
fun Avatar(
    name: String,
    address: String,
    images: Images?,
    size: Dp = 42.dp,
    selected: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val c = L.colors
    var logo by remember(address, c.isDark) { mutableStateOf<ImageBitmap?>(images?.cached(address, c.isDark)) }
    LaunchedEffect(address, c.isDark) {
        if (logo == null && images != null && address.isNotBlank() && !images.knownMissing(address, c.isDark)) {
            logo = images.logo(address, c.isDark)
        }
    }
    Box(modifier.size(size).clip(CircleShape), contentAlignment = Alignment.Center) {
        when {
            selected -> Box(Modifier.size(size).background(c.accent), contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.Check, null, tint = c.onAccent, modifier = Modifier.size(size * 0.5f))
            }
            logo != null -> Box(
                Modifier.size(size).background(Color.White).border(1.dp, c.border, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Image(logo!!, null, contentScale = ContentScale.Fit, modifier = Modifier.size(size * 0.72f).clip(RoundedCornerShape(6.dp)))
            }
            else -> {
                val bg = colorFor(address.ifBlank { name })
                Box(Modifier.size(size).background(bg), contentAlignment = Alignment.Center) {
                    Text(
                        initialsOf(name, address),
                        color = Color.White,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = (size.value * 0.36f).sp,
                    )
                }
            }
        }
    }
}

fun lockColor(lock: LockInfo, colors: com.lamboorg.mail.ui.theme.LamboorgColors): Color = when (lock.color) {
    "proton" -> colors.lockProton
    "pgp" -> colors.lockPgp
    "open" -> colors.text3
    else -> colors.text2
}

/** Proton-style lock: blue for Proton end-to-end, green for PGP, gray for zero-access, open for none. */
@Composable
fun LockIcon(lock: LockInfo, size: Dp = 16.dp, modifier: Modifier = Modifier) {
    val c = L.colors
    if (lock.color == "none") return
    val tint = lockColor(lock, c)
    Box(modifier.size(size + 4.dp), contentAlignment = Alignment.Center) {
        Icon(if (lock.fill == "open") Icons.Rounded.LockOpen else Icons.Rounded.Lock, lock.text, tint = tint, modifier = Modifier.size(size))
        val badge: ImageVector? = when (lock.fill) {
            "check" -> Icons.Rounded.Check
            "warning" -> Icons.Rounded.PriorityHigh
            "sign" -> Icons.Rounded.Edit
            else -> null
        }
        if (badge != null) {
            val badgeColor = if (lock.fill == "warning") c.danger else tint
            Box(
                Modifier.align(Alignment.BottomEnd).offset(1.dp, 1.dp).size(size * 0.62f).clip(CircleShape)
                    .background(c.page).padding(1.dp).clip(CircleShape).background(badgeColor),
                contentAlignment = Alignment.Center,
            ) { Icon(badge, null, tint = Color.White, modifier = Modifier.size(size * 0.45f)) }
        }
    }
}

fun fileIcon(mime: String, name: String): ImageVector {
    val m = mime.lowercase()
    val ext = name.substringAfterLast('.', "").lowercase()
    return when {
        m.startsWith("image/") -> Icons.Rounded.Image
        m == "application/pdf" || ext == "pdf" -> Icons.Rounded.PictureAsPdf
        m.startsWith("audio/") -> Icons.Rounded.AudioFile
        m.startsWith("video/") -> Icons.Rounded.VideoFile
        m.contains("zip") || m.contains("compressed") || ext in setOf("zip", "7z", "rar", "gz", "tar") -> Icons.Rounded.FolderZip
        m.contains("calendar") || ext == "ics" -> Icons.Rounded.Event
        m.contains("sheet") || m.contains("excel") || ext in setOf("xlsx", "xls", "csv", "ods") -> Icons.Rounded.TableChart
        m.startsWith("text/") || m.contains("word") || m.contains("document") || ext in setOf("doc", "docx", "odt", "txt", "md", "rtf") -> Icons.Rounded.Description
        else -> Icons.Rounded.InsertDriveFile
    }
}

fun formatSize(bytes: Long): String = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> "${(bytes / 1024.0).let { if (it < 10) "%.1f".format(it) else "%.0f".format(it) }} KB"
    else -> "%.1f MB".format(bytes / 1024.0 / 1024.0)
}

/** "14:05" today, "Mon" this week, "7 Dec" this year, "7 Dec 2024" before. */
fun shortTime(seconds: Long): String {
    val now = Calendar.getInstance()
    val t = Calendar.getInstance().apply { timeInMillis = seconds * 1000 }
    val d = Date(seconds * 1000)
    val sameDay = now.get(Calendar.YEAR) == t.get(Calendar.YEAR) && now.get(Calendar.DAY_OF_YEAR) == t.get(Calendar.DAY_OF_YEAR)
    val days = ((now.timeInMillis - t.timeInMillis) / 86_400_000L)
    return when {
        sameDay -> SimpleDateFormat("HH:mm", Locale.getDefault()).format(d)
        days < 6 -> SimpleDateFormat("EEE", Locale.getDefault()).format(d)
        now.get(Calendar.YEAR) == t.get(Calendar.YEAR) -> SimpleDateFormat("d MMM", Locale.getDefault()).format(d)
        else -> SimpleDateFormat("d MMM yyyy", Locale.getDefault()).format(d)
    }
}

fun longTime(seconds: Long): String = SimpleDateFormat("EEE d MMM yyyy, HH:mm", Locale.getDefault()).format(Date(seconds * 1000))

/** Proton label colors are hex strings like "#8080FF". */
fun parseHexColor(hex: String?, fallback: Color): Color = runCatching {
    val h = hex!!.removePrefix("#")
    Color(android.graphics.Color.parseColor("#" + if (h.length == 3) h.map { "$it$it" }.joinToString("") else h))
}.getOrDefault(fallback)
