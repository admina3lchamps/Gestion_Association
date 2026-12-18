import { downloadText } from './csv';
import { computeTaskDate } from './dates';

interface CalendarEntry {
  id?: number;
  date?: string;
  summary: string;
}

/** RFC 5545 : 75 octets par ligne, espace de continuation compris, sans couper un caractère. */
function fold(line: string): string {
  const encoder = new TextEncoder();
  let result = '';
  let bytes = 0;
  for (const char of line) {
    const size = encoder.encode(char).length;
    if (bytes + size > 75) {
      result += '\r\n ';
      bytes = 1;
    }
    result += char;
    bytes += size;
  }
  return result;
}

/** Une journée entière, sans conversion dans le fuseau de l'appareil. La fin est exclusive. */
export function calendarText(source: string, entries: CalendarEntry[]): string {
  const stamp = new Date().toISOString().replace(/[-:]|\.\d{3}/g, '');
  const lines = ['BEGIN:VCALENDAR', 'VERSION:2.0', 'PRODID:-//Gestion Association//Agenda//FR'];
  for (const { id, date, summary } of entries) {
    if (id == null || !date) continue;
    const title = summary.replace(/[\\;,]/g, '\\$&').replace(/\r\n?|\n/g, '\\n');
    lines.push('BEGIN:VEVENT', `UID:${source}-${id}@${location.hostname}`, `DTSTAMP:${stamp}`,
      `DTSTART;VALUE=DATE:${date.replaceAll('-', '')}`,
      `DTEND;VALUE=DATE:${computeTaskDate(date, 1).replaceAll('-', '')}`,
      `SUMMARY:${title}`, 'END:VEVENT');
  }
  if (lines.length === 3) return '';
  return [...lines, 'END:VCALENDAR', ''].map(fold).join('\r\n');
}

export function downloadCalendar(source: string, entries: CalendarEntry[]): boolean {
  const text = calendarText(source, entries);
  if (!text) return false;
  downloadText(`${source}.ics`, text, 'text/calendar;charset=utf-8');
  return true;
}
