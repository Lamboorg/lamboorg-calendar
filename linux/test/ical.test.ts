import { test } from 'node:test'
import assert from 'node:assert/strict'
import { DateTime } from 'luxon'
import { firstEvent, fold, formatProp, parseTime, parseTimeValue, timeProp, unfold } from '@shared/ical'
import { expand as expandRule, formatRule, parseRule } from '@shared/recurrence'

// Same cases as the Android ICalTest.
test('params, quotes and folding', () => {
  const text = 'BEGIN:VCALENDAR\r\nBEGIN:VEVENT\r\nUID:a@b\r\nSUMMARY:Hello\\, world\\nline two\r\nDESCRIPTION:long text that is\r\n  folded\r\nATTENDEE;CN="Doe; John":mailto:j@x\r\nDTSTART;TZID=Europe/Rome:20260310T090000\r\nEND:VEVENT\r\nEND:VCALENDAR'
  const ev = firstEvent(text)!
  assert.equal(ev.text('SUMMARY'), 'Hello, world\nline two')
  assert.equal(ev.text('DESCRIPTION'), 'long text that is folded')
  assert.equal(ev.first('ATTENDEE')!.params.CN, 'Doe; John')
  const t = parseTime(ev.first('DTSTART'), 'UTC')!
  assert.equal(t.ms, Date.parse('2026-03-10T08:00:00Z'))
  assert.equal(t.zone, 'Europe/Rome')
})

test('folds long utf-8 lines safely', () => {
  const line = 'SUMMARY:' + '日本語'.repeat(20)
  const folded = fold(line)
  for (const part of folded.split('\r\n')) assert.ok(new TextEncoder().encode(part).length <= 75)
  assert.deepEqual(unfold(folded), [line])
})

test('all-day dates', () => {
  const t = parseTimeValue('20261224', { VALUE: 'DATE' }, 'UTC')!
  assert.equal(t.allDay, true)
  assert.equal(formatProp(timeProp('DTSTART', t)), 'DTSTART;VALUE=DATE:20261224')
})

const run = (rule: string, start: string, zone: string, from: string, to: string, ex = new Set<number>()) =>
  expandRule(DateTime.fromISO(start, { zone }).toMillis(), zone, parseRule(rule)!, 3_600_000, Date.parse(from), Date.parse(to), ex)
const days = (r: number[], zone = 'utc') => r.map((ms) => DateTime.fromMillis(ms, { zone }).toISODate())

test('weekly by day with count', () => {
  assert.deepEqual(days(run('FREQ=WEEKLY;BYDAY=MO,WE;COUNT=4', '2026-12-07T10:00', 'UTC', '2026-12-01T00:00:00Z', '2027-02-01T00:00:00Z')), ['2026-12-07', '2026-12-09', '2026-12-14', '2026-12-16'])
})

test('monthly last friday until', () => {
  assert.deepEqual(days(run('FREQ=MONTHLY;BYDAY=-1FR;UNTIL=20270301T000000Z', '2026-12-25T18:00', 'UTC', '2026-12-01T00:00:00Z', '2027-12-01T00:00:00Z')), ['2026-12-25', '2027-01-29', '2027-02-26'])
})

test('keeps wall clock across DST', () => {
  const r = run('FREQ=DAILY', '2027-03-26T09:00', 'Europe/Rome', '2027-03-26T00:00:00Z', '2027-03-30T00:00:00Z')
  assert.equal(r.length, 4)
  assert.ok(r.every((ms) => DateTime.fromMillis(ms, { zone: 'Europe/Rome' }).hour === 9))
})

test('exdates and range start', () => {
  const skip = Date.parse('2026-01-03T08:00:00Z')
  const r = run('FREQ=DAILY;COUNT=5', '2026-01-01T08:00', 'UTC', '2026-01-02T00:00:00Z', '2026-02-01T00:00:00Z', new Set([skip]))
  assert.deepEqual(r.map((ms) => new Date(ms).getUTCDate()), [2, 4, 5])
})

test('yearly and monthly defaults', () => {
  assert.deepEqual(run('FREQ=YEARLY', '2024-02-29T12:00', 'UTC', '2024-01-01T00:00:00Z', '2029-01-01T00:00:00Z').map((ms) => new Date(ms).getUTCFullYear()), [2024, 2028])
  assert.deepEqual(run('FREQ=MONTHLY', '2026-01-31T12:00', 'UTC', '2026-01-01T00:00:00Z', '2026-06-01T00:00:00Z').map((ms) => new Date(ms).getUTCMonth() + 1), [1, 3, 5])
})

test('rule round trip', () => {
  const s = 'FREQ=WEEKLY;INTERVAL=2;COUNT=10;BYDAY=TU,TH'
  assert.equal(formatRule(parseRule(s)!), s)
})
