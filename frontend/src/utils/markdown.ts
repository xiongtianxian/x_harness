/**
 * 轻量 Markdown 渲染（无第三方依赖，先转义再解析，避免 XSS）。
 * 支持：标题、代码块、行内代码、粗体、斜体、链接、无序/有序列表、引用、分割线、段落。
 */
const ESCAPE_MAP: Record<string, string> = {
  '&': '&amp;',
  '<': '&lt;',
  '>': '&gt;',
  '"': '&quot;',
  "'": '&#39;'
}

function esc(s: string): string {
  return s.replace(/[&<>"']/g, c => ESCAPE_MAP[c])
}

/** 表格分隔行：|---|:---:|---:| */
function isTableSep(s: string): boolean {
  const t = s.trim()
  if (!t.includes('-') || !/^[\s|:-]+$/.test(t)) return false
  const cells = t.replace(/^\|/, '').replace(/\|$/, '').split('|')
  return cells.length > 0 && cells.every(c => /^:?-{2,}:?$/.test(c.trim()))
}

function splitRow(line: string): string[] {
  return line.trim().replace(/^\|/, '').replace(/\|$/, '').split('|').map(c => c.trim())
}

function renderTable(rows: string[][]): string {
  const head = rows[0] || []
  const body = rows.slice(1)
  const th = head.map(c => `<th>${c}</th>`).join('')
  const tb = body
    .map(r => '<tr>' + head.map((_, i) => `<td>${r[i] ?? ''}</td>`).join('') + '</tr>')
    .join('')
  return `<div class="md-table-wrap"><table><thead><tr>${th}</tr></thead><tbody>${tb}</tbody></table></div>`
}

export function renderMarkdown(src: string | null | undefined): string {
  if (!src) return ''
  const codes: string[] = []
  let text = String(src).replace(/\r\n/g, '\n')

  // 1. 抽出围栏代码块（先抽出，避免内部内容被后续替换破坏）
  text = text.replace(/```([\w+-]*)\n?([\s\S]*?)```/g, (_m, lang, code) => {
    const i = codes.length
    const language = lang || 'text'
    codes.push(
      `<div class="md-code"><div class="md-code-bar"><span>${esc(language)}</span></div>` +
        `<pre><code>${esc(String(code).replace(/\n$/, ''))}</code></pre></div>`
    )
    return `\n\u0000CODE${i}\u0000\n`
  })

  // 2. 整体转义
  text = esc(text)

  // 3. 行内语法
  text = text
    .replace(/`([^`\n]+)`/g, '<code class="md-inline">$1</code>')
    .replace(/\*\*([^*\n]+)\*\*/g, '<strong>$1</strong>')
    .replace(/(^|[^*\w])\*([^*\n]+)\*(?!\*)/g, '$1<em>$2</em>')
    .replace(/~~([^~\n]+)~~/g, '<del>$1</del>')
    .replace(/\[([^\]\n]+)\]\((https?:\/\/[^)\s]+)\)/g, '<a href="$2" target="_blank" rel="noopener noreferrer">$1</a>')

  // 4. 块级语法
  const lines = text.split('\n')
  const out: string[] = []
  let para: string[] = []
  let listType: 'ul' | 'ol' | null = null
  let quote: string[] = []

  const flushPara = () => {
    if (para.length) {
      out.push(`<p>${para.join('<br/>')}</p>`)
      para = []
    }
  }
  const flushList = () => {
    if (listType) {
      out.push(`</${listType}>`)
      listType = null
    }
  }
  const flushQuote = () => {
    if (quote.length) {
      out.push(`<blockquote>${quote.join('<br/>')}</blockquote>`)
      quote = []
    }
  }
  const flushAll = () => {
    flushPara()
    flushList()
    flushQuote()
  }

  for (let idx = 0; idx < lines.length; idx++) {
    const raw = lines[idx]
    const line = raw.trimEnd()

    // 表格：表头行 + 分隔行 + 若干数据行（标准 GFM 表格）
    if (line.includes('|') && idx + 1 < lines.length && isTableSep(lines[idx + 1])) {
      flushAll()
      const rows: string[][] = [splitRow(line)]
      idx += 2
      while (idx < lines.length && lines[idx].includes('|') && lines[idx].trim() !== '') {
        rows.push(splitRow(lines[idx]))
        idx++
      }
      idx--
      out.push(renderTable(rows))
      continue
    }

    const codeMatch = line.match(/^\u0000CODE(\d+)\u0000$/)
    if (codeMatch) {
      flushAll()
      out.push(codes[Number(codeMatch[1])] || '')
      continue
    }

    if (!line.trim()) {
      flushAll()
      continue
    }

    const heading = line.match(/^(#{1,4})\s+(.*)$/)
    if (heading) {
      flushAll()
      const level = heading[1].length
      out.push(`<h${level}>${heading[2]}</h${level}>`)
      continue
    }

    if (/^(-{3,}|\*{3,}|_{3,})$/.test(line.trim())) {
      flushAll()
      out.push('<hr/>')
      continue
    }

    const quoteMatch = line.match(/^&gt;\s?(.*)$/)
    if (quoteMatch) {
      flushPara()
      flushList()
      quote.push(quoteMatch[1])
      continue
    }

    const ulMatch = line.match(/^\s*[-*+]\s+(.*)$/)
    if (ulMatch) {
      flushPara()
      flushQuote()
      if (listType !== 'ul') {
        flushList()
        out.push('<ul>')
        listType = 'ul'
      }
      out.push(`<li>${ulMatch[1]}</li>`)
      continue
    }

    const olMatch = line.match(/^\s*\d+[.)]\s+(.*)$/)
    if (olMatch) {
      flushPara()
      flushQuote()
      if (listType !== 'ol') {
        flushList()
        out.push('<ol>')
        listType = 'ol'
      }
      out.push(`<li>${olMatch[1]}</li>`)
      continue
    }

    flushList()
    flushQuote()
    para.push(line.trim())
  }
  flushAll()

  return out.join('\n')
}
