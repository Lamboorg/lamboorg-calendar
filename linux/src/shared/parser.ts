import { DateTime } from 'luxon'

/**
 * "call mom tomorrow at 5pm" -> title + date + time. English and Japanese, same rules as
 * the Android app (TaskParser.kt): recognised date/time phrases are cut out, the rest is the title.
 */
export interface ParsedTask {
  title: string
  /** yyyy-MM-dd */
  date: string | null
  /** HH:mm */
  time: string | null
}

type Time = { h: number; m: number }
const T = (h: number, m = 0): Time => ({ h, m })

export function isJapanese(s: string): boolean {
  return /[぀-ヿ一-鿿]/.test(s)
}

export function parseTask(input: string, now: DateTime = DateTime.local()): ParsedTask {
  const text = input.trim()
  if (!text) return { title: '', date: null, time: null }
  return isJapanese(text) ? parseJa(text, now) : parseEn(text, now)
}

class State {
  date: DateTime | null = null
  time: Time | null = null
  dateTime: DateTime | null = null
  period: Time | null = null
  constructor(
    public text: string,
    readonly now: DateTime
  ) {}

  /** Finds the first match, lets [onMatch] use it, and cuts it out of the text. */
  take(regex: RegExp, onMatch: (g: string[]) => boolean): void {
    const m = regex.exec(this.text)
    if (!m) return
    const groups = Array.from(m, (x) => x ?? '')
    if (onMatch(groups)) {
      this.text = (this.text.slice(0, m.index) + ' ' + this.text.slice(m.index + m[0].length)).replace(/\s+/g, ' ').trim()
    }
  }

  result(clean: (s: string) => string): ParsedTask {
    let d = this.date
    let t = this.time
    if (this.dateTime && d == null && t == null) {
      d = this.dateTime.startOf('day')
      t = T(this.dateTime.hour, this.dateTime.minute)
    }
    if (t == null && this.period) t = this.period
    if (t != null && d == null) {
      d = this.now.startOf('day')
      if (d.set({ hour: t.h, minute: t.m }) < this.now) d = d.plus({ days: 1 })
    }
    return {
      title: clean(this.text),
      date: d ? d.toFormat('yyyy-MM-dd') : null,
      time: t ? `${String(t.h).padStart(2, '0')}:${String(t.m).padStart(2, '0')}` : null
    }
  }
}

/** Luxon weekday: 1 = Monday … 7 = Sunday */
function nextWeekday(from: DateTime, day: number, includeToday = true): DateTime {
  let diff = (day - from.weekday + 7) % 7
  if (diff === 0 && !includeToday) diff = 7
  return from.plus({ days: diff })
}

const guessPm = (hour: number) => (hour >= 1 && hour <= 6 ? hour + 12 : hour)

function upcomingDayOfMonth(today: DateTime, day: number): DateTime | null {
  for (let i = 0; i <= 2; i++) {
    const ym = today.startOf('month').plus({ months: i })
    if (day <= (ym.daysInMonth ?? 31)) {
      const d = ym.set({ day })
      if (d >= today) return d
    }
  }
  return null
}

function upcomingMonthDay(today: DateTime, month: number, day: number): DateTime | null {
  const make = (y: number) => {
    const d = DateTime.local(y, month, day)
    return d.isValid && d.month === month && d.day === day ? d : null
  }
  const d = make(today.year)
  if (!d) return null
  return d < today ? make(today.year + 1) : d
}

// ---- English ------------------------------------------------------------------------

const EN_NUMBERS: Record<string, number> = {
  zero: 0, oh: 0, one: 1, two: 2, three: 3, four: 4, five: 5, six: 6, seven: 7, eight: 8, nine: 9, ten: 10,
  eleven: 11, twelve: 12, thirteen: 13, fourteen: 14, fifteen: 15, sixteen: 16, seventeen: 17, eighteen: 18,
  nineteen: 19, twenty: 20, thirty: 30, forty: 40, fifty: 50
}
const EN_DAYS: Record<string, number> = {
  monday: 1, mon: 1, tuesday: 2, tue: 2, tues: 2, wednesday: 3, wed: 3, thursday: 4, thu: 4, thur: 4, thurs: 4,
  friday: 5, fri: 5, saturday: 6, sat: 6, sunday: 7, sun: 7
}
const EN_MONTHS = ['jan', 'feb', 'mar', 'apr', 'may', 'jun', 'jul', 'aug', 'sep', 'oct', 'nov', 'dec']
const MONTH_RX = '(january|february|march|april|may|june|july|august|september|october|november|december|jan|feb|mar|apr|jun|jul|aug|sept|sep|oct|nov|dec)'
const DAY_RX = '(monday|tuesday|wednesday|thursday|friday|saturday|sunday)'

/** "five thirty p m" -> "5 30 pm", "twenty five" -> "25". */
export function normalizeEn(s: string): string {
  const t =
    ' ' +
    s
      .toLowerCase()
      .replace(/[,!?]/g, ' ')
      .replace(/\ba\.?\s?m\.?(?=\s|$)/g, 'am')
      .replace(/\bp\.?\s?m\.?(?=\s|$)/g, 'pm')
      .replaceAll("o'clock", 'oclock')
      .replaceAll('o clock', 'oclock') +
    ' '
  const words = t.trim().split(/\s+/)
  const out: string[] = []
  let i = 0
  while (i < words.length) {
    const w = words[i]
    const n = EN_NUMBERS[w]
    if (n !== undefined && !(w === 'oh' && (i === 0 || EN_NUMBERS[words[i - 1]] === undefined))) {
      let value = n
      if (n >= 20 && i + 1 < words.length) {
        const next = EN_NUMBERS[words[i + 1]]
        if (next !== undefined && next >= 1 && next <= 9) {
          value += next
          i++
        }
      }
      if (w === 'oh' && i + 1 < words.length) {
        const next = EN_NUMBERS[words[i + 1]]
        if (next !== undefined && next >= 1 && next <= 9) {
          out.push('0' + next)
          i += 2
          continue
        }
      }
      out.push(String(value))
    } else out.push(w)
    i++
  }
  return out
    .join(' ')
    .replace(/\b(\d{1,2}) (\d{2}) ?(am|pm)\b/g, '$1:$2 $3')
    .replace(/\b(\d{1,2})(am|pm)\b/g, '$1 $2')
    .replace(/\ba half\b/g, 'half')
}

function parseEn(raw: string, now: DateTime): ParsedTask {
  const st = new State(normalizeEn(raw), now)
  const today = now.startOf('day')

  st.take(/\bin (\d+|an?|half an?) (minutes?|mins?|hours?|hrs?|days?|weeks?)\b/, (g) => {
    const q = g[1]
    const unit = g[2]
    const n = q.startsWith('half') ? 0 : q === 'a' || q === 'an' ? 1 : parseInt(q, 10)
    st.dateTime = unit.startsWith('min')
      ? now.plus({ minutes: n })
      : unit.startsWith('h')
        ? q.startsWith('half')
          ? now.plus({ minutes: 30 })
          : now.plus({ hours: n })
        : unit.startsWith('d')
          ? now.plus({ days: n })
          : now.plus({ weeks: n })
    return true
  })
  st.take(/\b(?:at |by |around |@)?(\d{1,2})(?::(\d{2}))? ?(am|pm)\b/, (g) => {
    let h = parseInt(g[1], 10)
    const min = parseInt(g[2] || '0', 10)
    if (h > 12 || min > 59) return false
    if (g[3] === 'pm' && h < 12) h += 12
    if (g[3] === 'am' && h === 12) h = 0
    st.time = T(h, min)
    return true
  })
  if (!st.time)
    st.take(/\b(?:at |by |around )?(noon|midday|midnight)\b/, (g) => {
      st.time = g[1] === 'midnight' ? T(0) : T(12)
      return true
    })
  if (!st.time)
    st.take(/\b(?:at |by |around )?half past (\d{1,2})\b/, (g) => {
      st.time = T(guessPm(parseInt(g[1], 10)) % 24, 30)
      return true
    })
  if (!st.time)
    st.take(/\b(?:at |by |around )?quarter (past|to) (\d{1,2})\b/, (g) => {
      const h = guessPm(parseInt(g[2], 10)) % 24
      st.time = g[1] === 'past' ? T(h, 15) : T((h + 23) % 24, 45)
      return true
    })
  if (!st.time)
    st.take(/\b(?:at |by |around )(\d{1,2})(?::(\d{2}))?(?: oclock)?\b/, (g) => {
      const h = parseInt(g[1], 10)
      const min = parseInt(g[2] || '0', 10)
      if (h > 23 || min > 59) return false
      st.time = T(!g[2] && h <= 12 ? guessPm(h) % 24 : h, min)
      return true
    })
  if (!st.time)
    st.take(/\b(\d{1,2}):(\d{2})\b/, (g) => {
      const h = parseInt(g[1], 10)
      const min = parseInt(g[2], 10)
      if (h > 23 || min > 59) return false
      st.time = T(h, min)
      return true
    })
  if (!st.time)
    st.take(/\b(\d{1,2}) oclock\b/, (g) => {
      st.time = T(guessPm(parseInt(g[1], 10)) % 24, 0)
      return true
    })

  st.take(/\b(?:on )?(?:the )?day after tomorrow\b/, () => {
    st.date = today.plus({ days: 2 })
    return true
  })
  st.take(/\b(today|tonight|tomorrow|tmrw|tmr)\b/, (g) => {
    const w = g[1]
    st.date = w.startsWith('t') && w !== 'today' && w !== 'tonight' ? today.plus({ days: 1 }) : today
    if (w === 'tonight') st.period = T(20)
    return true
  })
  st.take(new RegExp(`\\b(?:on )?(next|this|coming)? ?${DAY_RX}\\b`), (g) => {
    const day = EN_DAYS[g[2]]
    if (!day) return false
    st.date = g[1] === 'next' ? nextWeekday(today, day, false) : nextWeekday(today, day, true)
    return true
  })
  st.take(/\bnext week\b/, () => {
    st.date = nextWeekday(today, 1, false)
    return true
  })
  st.take(new RegExp(`\\b(?:on )?${MONTH_RX} (\\d{1,2})(?:st|nd|rd|th)?\\b`), (g) => {
    st.date = upcomingMonthDay(today, EN_MONTHS.indexOf(g[1].slice(0, 3)) + 1, parseInt(g[2], 10))
    return st.date != null
  })
  st.take(new RegExp(`\\b(?:on )?(?:the )?(\\d{1,2})(?:st|nd|rd|th)? (?:of )?${MONTH_RX}\\b`), (g) => {
    st.date = upcomingMonthDay(today, EN_MONTHS.indexOf(g[2].slice(0, 3)) + 1, parseInt(g[1], 10))
    return st.date != null
  })
  st.take(/\b(?:on )?(\d{1,2})\/(\d{1,2})\b/, (g) => {
    st.date = upcomingMonthDay(today, parseInt(g[1], 10), parseInt(g[2], 10))
    return st.date != null
  })
  st.take(/\b(?:on )?the (\d{1,2})(?:st|nd|rd|th)\b/, (g) => {
    st.date = upcomingDayOfMonth(today, parseInt(g[1], 10))
    return st.date != null
  })
  st.take(/\b(?:in the |this )?(morning|afternoon|evening|night)\b/, (g) => {
    st.period = g[1] === 'morning' ? T(9) : g[1] === 'afternoon' ? T(15) : g[1] === 'evening' ? T(19) : T(20)
    return true
  })
  return st.result(cleanEn)
}

const EN_PREFIXES = [
  'hey', 'ok', 'okay', 'please', 'can you', 'could you', 'remind me to', 'remind me', 'remember to', 'i need to',
  'i have to', "i've got to", 'ive got to', 'i gotta', "don't forget to", 'dont forget to', 'add a task to',
  'add task to', 'add a task', 'add task', 'new task', 'to do', 'todo', 'task'
]

function cleanEn(s: string): string {
  let t = ` ${s} `
  let changed = true
  while (changed) {
    changed = false
    const trimmed = t.trim()
    for (const p of EN_PREFIXES) {
      if (trimmed === p || trimmed.startsWith(p + ' ')) {
        t = ' ' + trimmed.slice(p.length) + ' '
        changed = true
        break
      }
    }
  }
  t = t.trim()
  const dangling = /(^|\s)(at|on|by|for|the|in|to|and|please)$/
  while (dangling.test(t)) t = t.replace(dangling, '').trim()
  t = t.replace(/\s+/g, ' ').trim().replace(/[.,]+$/, '')
  return t.charAt(0).toUpperCase() + t.slice(1)
}

// ---- Japanese -----------------------------------------------------------------------

const KANJI_DIGITS: Record<string, number> = { '〇': 0, '零': 0, '一': 1, '二': 2, '三': 3, '四': 4, '五': 5, '六': 6, '七': 7, '八': 8, '九': 9 }
const JA_DAYS: Record<string, number> = { '月': 1, '火': 2, '水': 3, '木': 4, '金': 5, '土': 6, '日': 7 }
const JA_TAIL = '(?:の|に|までに|まで|から|は|、|,)?'

function kanjiNumber(s: string): number | null {
  if (!s) return null
  if (/^\d+$/.test(s)) return parseInt(s, 10)
  let total = 0
  let current = 0
  for (const ch of s) {
    if (ch === '十') {
      total += (current === 0 ? 1 : current) * 10
      current = 0
    } else if (ch === '百') {
      total += (current === 0 ? 1 : current) * 100
      current = 0
    } else if (KANJI_DIGITS[ch] !== undefined) current = current * 10 + KANJI_DIGITS[ch]
    else return null
  }
  return total + current
}

export function normalizeJa(s: string): string {
  let t = ''
  for (const ch of s) {
    const c = ch.charCodeAt(0)
    if (c >= 0xff10 && c <= 0xff19) t += String.fromCharCode(48 + c - 0xff10)
    else if (ch === '：') t += ':'
    else if (ch === '　') t += ' '
    else t += ch
  }
  // Speech engines put spaces between words in Japanese; drop them.
  t = t.replace(/(?<=[^A-Za-z0-9])\s+|\s+(?=[^A-Za-z0-9])/g, '')
  // Kanji numerals in front of counters: 三時 -> 3時, 十五分 -> 15分
  return t.replace(/[〇零一二三四五六七八九十百]+(?=時|分|日|月|週|年|ヶ月|か月|カ月)/g, (m) => {
    const n = kanjiNumber(m)
    return n == null ? m : String(n)
  })
}

function parseJa(raw: string, now: DateTime): ParsedTask {
  const st = new State(normalizeJa(raw), now)
  const today = now.startOf('day')
  const weekStart = today.minus({ days: today.weekday - 1 })

  st.take(new RegExp(`(\\d+)(分|時間半|時間|日|週間)後${JA_TAIL}`), (g) => {
    const n = parseInt(g[1], 10)
    st.dateTime =
      g[2] === '分'
        ? now.plus({ minutes: n })
        : g[2] === '時間'
          ? now.plus({ hours: n })
          : g[2] === '時間半'
            ? now.plus({ hours: n, minutes: 30 })
            : g[2] === '日'
              ? now.plus({ days: n })
              : now.plus({ weeks: n })
    return true
  })
  st.take(new RegExp(`(\\d{1,2})月(\\d{1,2})日${JA_TAIL}`), (g) => {
    st.date = upcomingMonthDay(today, parseInt(g[1], 10), parseInt(g[2], 10))
    return st.date != null
  })
  st.take(new RegExp(`(\\d{1,2})/(\\d{1,2})${JA_TAIL}`), (g) => {
    st.date = upcomingMonthDay(today, parseInt(g[1], 10), parseInt(g[2], 10))
    return st.date != null
  })
  st.take(new RegExp(`(明後日|あさって)${JA_TAIL}`), () => {
    st.date = today.plus({ days: 2 })
    return true
  })
  st.take(new RegExp(`(今日|きょう|本日|明日|あした|あす|今夜|今晩|こんや)${JA_TAIL}`), (g) => {
    st.date = ['明日', 'あした', 'あす'].includes(g[1]) ? today.plus({ days: 1 }) : today
    if (['今夜', '今晩', 'こんや'].includes(g[1])) st.period = T(20)
    return true
  })
  st.take(new RegExp(`(再来週|来週|今週)?の?([月火水木金土日])曜日?${JA_TAIL}`), (g) => {
    const day = JA_DAYS[g[2]]
    if (!day) return false
    st.date =
      g[1] === '来週'
        ? nextWeekday(weekStart.plus({ weeks: 1 }), day)
        : g[1] === '再来週'
          ? nextWeekday(weekStart.plus({ weeks: 2 }), day)
          : g[1] === '今週'
            ? nextWeekday(weekStart, day)
            : nextWeekday(today, day)
    return true
  })
  st.take(new RegExp(`(再来週|来週)${JA_TAIL}`), (g) => {
    st.date = weekStart.plus({ weeks: g[1] === '来週' ? 1 : 2 })
    return true
  })
  st.take(new RegExp(`(\\d{1,2})日${JA_TAIL}`), (g) => {
    st.date = upcomingDayOfMonth(today, parseInt(g[1], 10))
    return st.date != null
  })
  st.take(new RegExp(`(午前|午後|朝の?|夜の?|夕方の?|晩の?|昼の?)?(\\d{1,2})時(?!間)(半|(\\d{1,2})分)?(頃|ごろ)?${JA_TAIL}`), (g) => {
    let h = parseInt(g[2], 10)
    const min = g[3] === '半' ? 30 : g[4] ? parseInt(g[4], 10) : 0
    const marker = g[1].replace(/の$/, '')
    if (h > 24 || min > 59) return false
    if (['午後', '夜', '夕方', '晩'].includes(marker)) h = h < 12 ? h + 12 : h
    else if (['午前', '朝'].includes(marker)) h = h === 12 ? 0 : h
    else if (marker === '昼') h = h < 6 ? h + 12 : h
    else h = h === 24 ? 0 : guessPm(h)
    st.time = T(h % 24, min)
    return true
  })
  if (!st.time)
    st.take(new RegExp(`(\\d{1,2}):(\\d{2})${JA_TAIL}`), (g) => {
      const h = parseInt(g[1], 10)
      const min = parseInt(g[2], 10)
      if (h > 23 || min > 59) return false
      st.time = T(h, min)
      return true
    })
  if (!st.time)
    st.take(new RegExp(`(正午|お昼)${JA_TAIL}`), () => {
      st.time = T(12)
      return true
    })
  st.take(new RegExp(`(朝|午前中|午後|夕方|夜|晩)${JA_TAIL}`), (g) => {
    st.period = g[1] === '朝' || g[1] === '午前中' ? T(9) : g[1] === '午後' ? T(15) : g[1] === '夕方' ? T(17) : T(20)
    return true
  })
  return st.result(cleanJa)
}

const JA_SUFFIXES = [
  'ってリマインドしてください', 'ってリマインドして', 'とリマインドしてください', 'とリマインドして', 'をリマインドしてください',
  'をリマインドして', 'リマインドしてください', 'リマインドして', 'リマインド', 'と教えてください', 'って教えて', 'と教えて',
  'を追加して', 'を追加', 'って', 'ください', '。'
]
const JA_PREFIXES = ['リマインダー', 'リマインド', 'タスク追加', 'タスク', 'やること', '、']

function cleanJa(s: string): string {
  let t = s.replaceAll(' ', '')
  let changed = true
  while (changed) {
    changed = false
    for (const x of JA_SUFFIXES)
      if (t.endsWith(x) && t.length > x.length) {
        t = t.slice(0, -x.length)
        changed = true
      }
    for (const x of JA_PREFIXES)
      if (t.startsWith(x) && t.length > x.length) {
        t = t.slice(x.length)
        changed = true
      }
    for (const x of ['に', 'の', '、'])
      if (t.endsWith(x) && t.length > 1) {
        t = t.slice(0, -x.length)
        changed = true
      }
  }
  return t.trim()
}

/** Turns a parsed task into stored times: date-only tasks are due at 09:00, reminded at due time / 09:00. */
export function schedule(p: ParsedTask, remind = true, now = Date.now()): { dueUtc: number | null; dueHasTime: boolean; remindAtUtc: number | null } {
  if (!p.date) return { dueUtc: null, dueHasTime: false, remindAtUtc: null }
  const [hh, mm] = (p.time ?? '09:00').split(':').map(Number)
  const due = DateTime.fromISO(p.date).set({ hour: hh, minute: mm }).toMillis()
  const morning = DateTime.fromISO(p.date).set({ hour: 9 }).toMillis()
  const remindAt = !remind ? null : p.time ? due : morning > now ? morning : null
  return { dueUtc: due, dueHasTime: p.time != null, remindAtUtc: remindAt }
}
