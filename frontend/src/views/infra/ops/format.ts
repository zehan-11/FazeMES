export const bytes = (n?: number) => {
  if (n == null || n < 0) return '—'
  const index = Math.min(4, Math.floor(Math.log(Math.max(1, n)) / Math.log(1024)))
  return (n / 1024 ** index).toFixed(index ? 1 : 0) + ' ' + ['B', 'KiB', 'MiB', 'GiB', 'TiB'][index]
}
export const percent = (n?: number) => (n == null ? '—' : Number(n).toFixed(1) + '%')
export const duration = (millis: number) => {
  const seconds = Math.floor(millis / 1000)
  return [Math.floor(seconds / 3600), Math.floor(seconds / 60) % 60, seconds % 60]
    .map((v) => String(v).padStart(2, '0'))
    .join(':')
}
