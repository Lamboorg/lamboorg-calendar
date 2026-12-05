import { test } from 'node:test'
import assert from 'node:assert/strict'
import { DateTime } from 'luxon'
import { parseTask } from '@shared/parser'

// Same cases as the Android TaskParserTest.
const now = DateTime.local(2026, 12, 5, 10, 0) // Saturday
const check = (input: string, title: string, date: string | null, time: string | null) => {
  const p = parseTask(input, now)
  assert.deepEqual(p, { title, date, time }, input)
}

test('english', () => {
  check('remind me to call mom tomorrow at 5pm', 'Call mom', '2026-12-06', '17:00')
  check('buy milk on friday at ten thirty a m', 'Buy milk', '2026-12-11', '10:30')
  check('dentist next tuesday 3:30 pm', 'Dentist', '2026-12-08', '15:30')
  check('in 2 hours take meds', 'Take meds', '2026-12-05', '12:00')
  check('meeting on december 12 at 14:00', 'Meeting', '2026-12-12', '14:00')
  check('pay rent on the 28th', 'Pay rent', '2026-12-28', null)
  check('gym tonight', 'Gym', '2026-12-05', '20:00')
  check('call dad at 6', 'Call dad', '2026-12-05', '18:00')
  check('five thirty p m tomorrow submit report', 'Submit report', '2026-12-06', '17:30')
  check('water the plants', 'Water the plants', null, null)
  check('standup at 9am', 'Standup', '2026-12-06', '09:00')
})

test('japanese', () => {
  check('明日の午後3時に歯医者', '歯医者', '2026-12-06', '15:00')
  check('金曜日の10時に牛乳を買う', '牛乳を買う', '2026-12-11', '10:00')
  check('来週の月曜日 会議', '会議', '2026-12-07', null)
  check('3時間後に薬を飲む', '薬を飲む', '2026-12-05', '13:00')
  check('12月12日14時に打ち合わせ', '打ち合わせ', '2026-12-12', '14:00')
  check('今日の夜8時にジム', 'ジム', '2026-12-05', '20:00')
  check('あした 三時半 レポート提出', 'レポート提出', '2026-12-06', '15:30')
  check('歯医者 明日 3時', '歯医者', '2026-12-06', '15:00')
  check('3時間勉強する', '3時間勉強する', null, null)
  check('Zoom会議 明後日 朝9時', 'Zoom会議', '2026-12-07', '09:00')
})
