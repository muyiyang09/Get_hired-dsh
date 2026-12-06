/**
 * Resume page: import a text-based resume, review the generated draft, then
 * write it back. Also scores the resume and exports a standalone HTML report.
 * OCR is explicitly out of scope — scanned files are rejected with a readable
 * reason instead of a silent empty draft.
 * @module dsh-get-jobs/client/pages/resume
 */
import React, { useEffect, useRef, useState } from 'react'

import type { AutoTailorState, ResumeEvaluation, ResumeImageResult, TailoredResume } from '../api.js'
import { Badge, Button, Card, Empty, ErrorState, Field, Icon, Input, Skeleton, Spacer, Textarea, Toggle } from '../components.js'
import { useBackend, useResource } from '../hooks.js'
import { pageStyle, tokens } from '../theme.js'

/** Draft shape returned by `POST /api/resume/parse`. */
interface Draft {
  introduce?: string
  prompt?: string
  sayHi?: string
  keywords?: string[]
  cities?: string[]
  notes?: string[]
}

/** Extra facts about the upload, shown as a subtitle. */
interface ParsedMeta {
  format?: string
  pages?: number
  chars?: number
  truncated?: boolean
}

/**
 * Read a JSON error body, falling back to the raw text.
 *
 * 413 由容器在进 controller 之前抛出，body 是空的，所以按状态码补一句可读提示，
 * 否则用户只会看到"解析失败（413）"。
 */
async function errorMessage(response: Response, fallback: string): Promise<string> {
  const text = await response.text()
  if (response.status === 413) return '文件超过 10 MB，请压缩后再导入。'
  try {
    const parsed = JSON.parse(text) as { message?: string }
    if (parsed.message) return parsed.message
  } catch {
    /* not JSON — fall through to the raw body */
  }
  return text && text.length < 300 ? text : fallback
}

/** Trigger a browser download for an already-fetched blob. */
function downloadBlob(blob: Blob, filename: string): void {
  if (typeof URL.createObjectURL !== 'function') return
  const url = URL.createObjectURL(blob)
  const link = document.createElement('a')
  link.href = url
  link.download = filename
  document.body.appendChild(link)
  link.click()
  link.remove()
  setTimeout(() => URL.revokeObjectURL(url), 1000)
}

/** Two-step flow: parse → review → apply. Plus scoring and report export. */
export function Resume(): React.ReactElement {
  const backend = useBackend()
  const api = backend.api
  const [busy, setBusy] = useState<'parse' | 'apply' | 'evaluate' | undefined>(undefined)
  const [draft, setDraft] = useState<Draft | undefined>(undefined)
  const [meta, setMeta] = useState<ParsedMeta | undefined>(undefined)
  const [error, setError] = useState<string | undefined>(undefined)
  const [notice, setNotice] = useState<string | undefined>(undefined)
  const [evaluation, setEvaluation] = useState<ResumeEvaluation | undefined>(undefined)
  const [evalError, setEvalError] = useState<string | undefined>(undefined)
  const [fileName, setFileName] = useState<string | undefined>(undefined)
  const [imaging, setImaging] = useState(false)
  const [imageResult, setImageResult] = useState<ResumeImageResult | undefined>(undefined)
  const [imageError, setImageError] = useState<string | undefined>(undefined)
  // 按 JD 定制：JD/岗位信息由用户粘贴，生成结果只保存在当前面板内存里
  const [jd, setJd] = useState('')
  const [jobTitle, setJobTitle] = useState('')
  const [company, setCompany] = useState('')
  const [tailoring, setTailoring] = useState(false)
  const [tailored, setTailored] = useState<TailoredResume | undefined>(undefined)
  const [tailorError, setTailorError] = useState<string | undefined>(undefined)
  const [tailorNotice, setTailorNotice] = useState<string | undefined>(undefined)
  const [exporting, setExporting] = useState<'docx' | 'pdf' | undefined>(undefined)
  // HR 要简历时自动生成：开关、最近扫描状态和自动生成结果
  const [autoState, setAutoState] = useState<AutoTailorState | undefined>(undefined)
  const [autoBusy, setAutoBusy] = useState(false)
  const [autoError, setAutoError] = useState<string | undefined>(undefined)
  const [autoNotice, setAutoNotice] = useState<string | undefined>(undefined)
  const autoSeenRef = useRef<number | undefined>(undefined)
  const autoInitializedRef = useRef(false)
  const inputRef = useRef<HTMLInputElement>(null)
  // 评估要重新上传原始文件（后端不保存简历），所以这里留住最近一次选择
  const lastFile = useRef<File | undefined>(undefined)

  const profile = useResource(
    async () => (api ? api.aiProfile() : undefined),
    [backend.revision, api?.baseUrl],
  )

  async function upload(file: File): Promise<void> {
    if (!api) return
    setBusy('parse')
    setError(undefined)
    setNotice(undefined)
    setEvalError(undefined)
    setTailored(undefined)
    setTailorError(undefined)
    setTailorNotice(undefined)
    lastFile.current = file
    setFileName(file.name)
    try {
      const body = new FormData()
      body.append('file', file)
      const response = await fetch(`${api.baseUrl}/api/resume/parse`, { method: 'POST', body })
      if (!response.ok) throw new Error(await errorMessage(response, `解析失败（${response.status}）`))
      const payload = await response.json() as { draft?: Draft; meta?: ParsedMeta }
      setDraft(payload.draft ?? {})
      setMeta(payload.meta)
      setNotice(`已解析 ${file.name}`)
      // 解析成功时后端已把这简历存到本机数据库；刷新一下自动生成卡片里的保存状态，
      // 不用等 60 秒轮询，也不用再上传一次文件。
      void api.autoTailorState().then(setAutoState).catch(() => {})
    } catch (caught) {
      setError(caught instanceof Error ? caught.message : String(caught))
    } finally {
      setBusy(undefined)
      if (inputRef.current) inputRef.current.value = ''
    }
  }

  async function apply(): Promise<void> {
    if (!api || !draft) return
    setBusy('apply')
    setError(undefined)
    try {
      const response = await fetch(`${api.baseUrl}/api/ai/apply-draft`, {
        method: 'POST',
        headers: { 'content-type': 'application/json' },
        body: JSON.stringify({
          introduce: draft.introduce ?? '',
          prompt: draft.prompt ?? '',
          sayHi: draft.sayHi ?? '',
          keywords: draft.keywords ?? [],
        }),
      })
      if (!response.ok) throw new Error(await errorMessage(response, `写回失败（${response.status}）`))
      const payload = await response.json() as { message?: string }
      setNotice(payload.message ?? '已写回 AI 配置')
      profile.reload()
    } catch (caught) {
      setError(caught instanceof Error ? caught.message : String(caught))
    } finally {
      setBusy(undefined)
    }
  }

  /** 让模型给简历打分。耗时通常 10-30 秒，期间按钮与卡片都显示 loading。 */
  async function evaluate(): Promise<void> {
    if (!api || (!lastFile.current && !fileName)) {
      setEvalError('请先导入一份简历，再开始评估。')
      return
    }
    setBusy('evaluate')
    setEvalError(undefined)
    setNotice(undefined)
    try {
      const payload = await api.evaluateResume(lastFile.current)
      setEvaluation(payload.evaluation)
      setNotice(`评估完成：${payload.evaluation.score} 分`)
    } catch (caught) {
      setEvalError(caught instanceof Error ? caught.message : String(caught))
    } finally {
      setBusy(undefined)
    }
  }

  /** 导出一份可独立打开的 HTML 报告（可再打印成 PDF）。 */
  function downloadReport(): void {
    if (!evaluation) return
    const html = buildReportHtml(evaluation, fileName)
    const blob = new Blob([html], { type: 'text/html;charset=utf-8' })
    if (typeof URL.createObjectURL !== 'function') return
    const url = URL.createObjectURL(blob)
    const link = document.createElement('a')
    link.href = url
    link.download = `简历评估报告-${new Date().toISOString().slice(0, 10)}.html`
    document.body.appendChild(link)
    link.click()
    link.remove()
    setTimeout(() => URL.revokeObjectURL(url), 1000)
  }

  /**
   * 把简历排成长图，并直接写成 Boss 图片简历。
   *
   * 一个请求做两件事：后端渲染 + 落盘到和手动上传同一个位置。所以生成完
   * 投递时勾着「发送图片简历」就会发这张图，不需要用户再去投递配置页传一次。
   */
  async function generateImage(): Promise<void> {
    if (!api || (!lastFile.current && !fileName)) {
      setImageError('请先导入一份简历，再生成。')
      return
    }
    setImaging(true)
    setImageError(undefined)
    setNotice(undefined)
    try {
      const payload = await api.generateResumeImage(lastFile.current)
      setImageResult(payload)
      setNotice(`长图已生成并同步到 Boss 图片简历（${payload.image.width}×${payload.image.height}）`)
    } catch (caught) {
      setImageError(caught instanceof Error ? caught.message : String(caught))
    } finally {
      setImaging(false)
    }
  }

  /** 按 JD 生成一页纸定制简历（只返回结构化内容，不落盘）。 */
  async function tailor(): Promise<void> {
    if (!api || (!lastFile.current && !fileName)) {
      setTailorError('请先导入一份简历，再按 JD 定制。')
      return
    }
    if (jd.trim().length < 10) {
      setTailorError('请先粘贴目标岗位的 JD（至少 10 个字）。')
      return
    }
    setTailoring(true)
    setTailorError(undefined)
    setTailorNotice(undefined)
    try {
      const payload = await api.tailorResume(lastFile.current, jd.trim(), jobTitle.trim(), company.trim())
      setTailored(payload.resume)
      setTailorNotice(payload.generatedAt ? `生成于 ${payload.generatedAt}` : '已生成定制简历')
    } catch (caught) {
      setTailorError(caught instanceof Error ? caught.message : String(caught))
    } finally {
      setTailoring(false)
    }
  }

  /** 下载定制简历 DOCX/PDF。 */
  async function downloadTailored(format: 'docx' | 'pdf'): Promise<void> {
    if (!api || !tailored) return
    setExporting(format)
    setTailorError(undefined)
    try {
      const blob = await api.exportTailoredResume(tailored, format, jobTitle.trim(), company.trim())
      if (typeof URL.createObjectURL !== 'function') return
      const url = URL.createObjectURL(blob)
      const link = document.createElement('a')
      link.href = url
      const name = [company.trim(), jobTitle.trim()].filter(Boolean).join('-')
        .replace(/[\\/:*?"<>|\s]+/g, '_') || '目标岗位'
      link.download = `定制简历-${name}.${format}`
      document.body.appendChild(link)
      link.click()
      link.remove()
      setTimeout(() => URL.revokeObjectURL(url), 1000)
    } catch (caught) {
      setTailorError(caught instanceof Error ? caught.message : String(caught))
    } finally {
      setExporting(undefined)
    }
  }

  /** 开启/关闭「HR 要简历时自动生成」；开启时顺手保存当前简历文本。 */
  async function toggleAuto(next: boolean): Promise<void> {
    if (!api || autoBusy) return
    setAutoBusy(true)
    setAutoError(undefined)
    setAutoNotice(undefined)
    try {
      const state = await api.setAutoTailor(next, next ? lastFile.current ?? undefined : undefined)
      setAutoState(state)
      setAutoNotice(next ? '已开启：HR 要简历时会自动生成并提醒你' : '已关闭自动生成')
      if (next && typeof Notification !== 'undefined' && Notification.permission === 'default') {
        void Notification.requestPermission()
      }
    } catch (caught) {
      setAutoError(caught instanceof Error ? caught.message : String(caught))
    } finally {
      setAutoBusy(false)
    }
  }

  /** 手动触发一轮 Boss 聊天扫描。 */
  async function scanNow(): Promise<void> {
    if (!api || autoBusy) return
    setAutoBusy(true)
    setAutoError(undefined)
    setAutoNotice(undefined)
    try {
      const result = await api.scanAutoTailor()
      setAutoNotice(result.message || '已开始扫描')
      if (result.state) setAutoState(result.state)
    } catch (caught) {
      setAutoError(caught instanceof Error ? caught.message : String(caught))
    } finally {
      setAutoBusy(false)
    }
  }

  /** 重试一条失败的自动生成结果。 */
  async function retryAuto(id: number): Promise<void> {
    if (!api || autoBusy) return
    setAutoBusy(true)
    setAutoError(undefined)
    try {
      const result = await api.retryAutoTailor(id)
      setAutoNotice(result.message || '已重新生成')
      if (result.state) setAutoState(result.state)
    } catch (caught) {
      setAutoError(caught instanceof Error ? caught.message : String(caught))
    } finally {
      setAutoBusy(false)
    }
  }

  /** 下载自动生成结果。 */
  async function downloadAuto(id: number, format: 'docx' | 'pdf'): Promise<void> {
    if (!api || autoBusy) return
    setAutoBusy(true)
    setAutoError(undefined)
    try {
      const blob = await api.downloadAutoTailor(id, format)
      const item = autoState?.results.find((result) => result.id === id)
      const name = [item?.company, item?.jobName].filter(Boolean).join('-')
        .replace(/[\\/:*?"<>|\s]+/g, '_') || '目标岗位'
      downloadBlob(blob, `定制简历-${name}.${format}`)
    } catch (caught) {
      setAutoError(caught instanceof Error ? caught.message : String(caught))
    } finally {
      setAutoBusy(false)
    }
  }

  /** 清除保存的简历文本，同时关闭自动生成。 */
  async function clearAutoProfile(): Promise<void> {
    if (!api || autoBusy) return
    setAutoBusy(true)
    setAutoError(undefined)
    try {
      const state = await api.clearAutoTailorProfile()
      setAutoState(state)
      // 保存的简历没了，页面上的恢复状态也一并清掉，避免显示"已就绪"却无法操作。
      lastFile.current = undefined
      setFileName(undefined)
      setDraft(undefined)
      setMeta(undefined)
      setEvaluation(undefined)
      setEvalError(undefined)
      setImageResult(undefined)
      setImageError(undefined)
      setTailored(undefined)
      setTailorError(undefined)
      setNotice(undefined)
      setAutoNotice('已清除保存的简历文本，并关闭自动生成')
    } catch (caught) {
      setAutoError(caught instanceof Error ? caught.message : String(caught))
    } finally {
      setAutoBusy(false)
    }
  }

  /** 下载长图到本地；跨域下 `a[download]` 会被忽略，所以先取 blob。 */
  async function downloadLongImage(): Promise<void> {
    if (!api || !imageResult) return
    try {
      const response = await fetch(`${api.baseUrl}${imageResult.image.previewUrl}`)
      if (!response.ok) throw new Error(`下载失败（${response.status}）`)
      const blob = await response.blob()
      if (typeof URL.createObjectURL !== 'function') return
      const url = URL.createObjectURL(blob)
      const link = document.createElement('a')
      link.href = url
      link.download = `简历长图.${imageResult.image.format === 'jpg' ? 'jpg' : 'png'}`
      document.body.appendChild(link)
      link.click()
      link.remove()
      setTimeout(() => URL.revokeObjectURL(url), 1000)
    } catch (caught) {
      setImageError(caught instanceof Error ? caught.message : String(caught))
    }
  }

  // 打开页面时恢复最近一次导入的简历：文件名、解析草稿和元信息。
  // 正文留在后端，评估 / 定制 / 长图在没带文件时会自动改用已保存文本；
  // 读取失败（旧后端或数据库问题）不打扰用户，手动导入照常可用。
  useEffect(() => {
    const client = api
    if (!client) return
    let cancelled = false
    void client.resumeProfile().then((saved) => {
      if (cancelled || !saved.exists) return
      if (saved.filename) setFileName((current) => current ?? saved.filename)
      if (saved.draft) setDraft((current) => current ?? (saved.draft as unknown as Draft))
      if (saved.meta) setMeta((current) => current ?? (saved.meta as unknown as ParsedMeta))
      setNotice((current) => current ?? (saved.filename
        ? `已载入上次导入的简历：${saved.filename}`
        : '已载入上次导入的简历'))
    }).catch(() => {
      // 恢复已保存简历是附加能力，读取失败不阻塞手动导入
    })
    return () => { cancelled = true }
  }, [api])

  useEffect(() => {
    const client = api
    if (!client) return
    let cancelled = false
    const load = async (): Promise<void> => {
      try {
        const state = await client.autoTailorState()
        if (cancelled) return
        setAutoState(state)
        const latest = state.results?.[0]
        if (!autoInitializedRef.current) {
          autoInitializedRef.current = true
          autoSeenRef.current = latest?.id
        } else if (latest && latest.status === 'success' && latest.id !== autoSeenRef.current) {
          autoSeenRef.current = latest.id
          if (typeof Notification !== 'undefined' && Notification.permission === 'granted') {
            new Notification('HR 要简历，已生成适配简历', {
              body: [latest.company, latest.jobName].filter(Boolean).join(' · ') || '打开简历页查看',
            })
          }
        }
      } catch {
        // 自动生成状态是附加功能，读取失败不影响手动定制
      }
    }
    void load()
    const timer = window.setInterval(() => { void load() }, 60_000)
    return () => {
      cancelled = true
      window.clearInterval(timer)
    }
  }, [api])

  const notes = draft?.notes ?? []
  const evaluating = busy === 'evaluate'
  const tailoredSectionTitle: React.CSSProperties = {
    fontSize: tokens.font.xs,
    fontWeight: 600,
    color: tokens.color.textMuted,
    marginBottom: 4,
  }

  return (
    <div style={pageStyle}>
      <div style={{ display: 'flex', alignItems: 'center', gap: 10 }}>
        <h2 style={{ margin: 0, fontSize: tokens.font.xl, fontWeight: 600 }}>简历</h2>
        {notice ? <Badge tone="success">{notice}</Badge> : null}
        <Spacer />
        <input
          ref={inputRef}
          type="file"
          accept=".pdf,.docx,.txt,.md"
          style={{ display: 'none' }}
          onChange={(event) => {
            const file = event.target.files?.[0]
            if (file) void upload(file)
          }}
        />
        <Button
          icon="check"
          onClick={evaluate}
          disabled={busy !== undefined || imaging || !api || !fileName}
          title={fileName ? '让 AI 给这份简历打分' : '先导入简历'}
        >
          {evaluating ? 'AI 评估中…' : 'AI 评估打分'}
        </Button>
        <Button
          tone="primary"
          icon="upload"
          onClick={() => inputRef.current?.click()}
          disabled={busy !== undefined || imaging || !api}
        >
          {busy === 'parse' ? '解析中…' : '导入简历'}
        </Button>
      </div>

      {error ? <ErrorState message={error} /> : null}

      <div style={{ display: 'grid', gridTemplateColumns: 'minmax(0, 1fr) minmax(0, 1.4fr)', gap: tokens.space(3) }}>
        <Card title="当前 AI 配置">
          {profile.loading ? <Skeleton height={80} /> : profile.data ? (
            <div style={{ display: 'flex', flexDirection: 'column', gap: tokens.space(3) }}>
              <Field label="自我介绍（introduce）">
                <div style={readonlyBox(90)}>{profile.data.introduce || '（空）'}</div>
              </Field>
              <Field label="打招呼提示词（prompt）">
                <div style={readonlyBox(120)}>{profile.data.prompt || '（空）'}</div>
              </Field>
            </div>
          ) : <Empty title="读取不到 AI 配置" hint="确认后端已启动" action={<Button onClick={profile.reload}>重试</Button>} />}
        </Card>

        <Card
          title="解析草稿"
          actions={draft ? (
            <Button tone="primary" icon="check" onClick={apply} disabled={busy !== undefined}>
              {busy === 'apply' ? '写回中…' : '写回配置'}
            </Button>
          ) : undefined}
          compact
        >
          {!draft ? (
            <Empty
              title={fileName ? '已保存简历，暂无解析草稿' : '还没有解析结果'}
              hint={fileName
                ? `已载入：${fileName}，可直接评估或按 JD 定制；重新导入一次即可恢复解析草稿。`
                : '支持文本型 PDF、DOCX、TXT、MD，10 MB 以内。扫描件不在本期支持范围内。'}
              action={<Button icon="upload" onClick={() => inputRef.current?.click()}>选择文件</Button>}
            />
          ) : (
            <div style={{ display: 'flex', flexDirection: 'column', gap: tokens.space(3) }}>
              {meta ? (
                <div style={{ display: 'flex', gap: 6, flexWrap: 'wrap', fontSize: tokens.font.xs, color: tokens.color.textFaint }}>
                  <Badge tone="neutral">{meta.format ?? '未知格式'}</Badge>
                  {meta.pages ? <Badge tone="neutral">{meta.pages} 页</Badge> : null}
                  <Badge tone="neutral">{meta.chars ?? 0} 字</Badge>
                  {meta.truncated ? <Badge tone="warning">已截断</Badge> : null}
                </div>
              ) : null}

              {notes.length > 0 ? (
                <div style={{
                  padding: '8px 10px',
                  borderRadius: tokens.radius.md,
                  border: `1px solid ${tokens.color.border}`,
                  background: tokens.color.surface,
                  fontSize: tokens.font.sm,
                  color: tokens.color.textMuted,
                  display: 'flex',
                  flexDirection: 'column',
                  gap: 4,
                }}>
                  {notes.map((note) => <div key={note}>· {note}</div>)}
                </div>
              ) : null}

              <Field label="自我介绍" hint="可直接编辑，写回时以此为准；留空表示不修改">
                <Textarea
                  value={draft.introduce ?? ''}
                  onChange={(event) => setDraft({ ...draft, introduce: event.target.value })}
                />
              </Field>

              <Field label="打招呼提示词" hint="Boss 的 AI 打招呼读这一条">
                <Textarea
                  value={draft.prompt ?? ''}
                  onChange={(event) => setDraft({ ...draft, prompt: event.target.value })}
                />
              </Field>

              <Field label="固定开场白" hint="关闭 AI 时使用，写入 boss_config.say_hi">
                <Textarea
                  value={draft.sayHi ?? ''}
                  rows={3}
                  onChange={(event) => setDraft({ ...draft, sayHi: event.target.value })}
                />
              </Field>

              {draft.keywords && draft.keywords.length > 0 ? (
                <Field label="推荐关键词" hint="写回后覆盖 boss_config.keywords">
                  <div style={{ display: 'flex', gap: 6, flexWrap: 'wrap' }}>
                    {draft.keywords.map((keyword) => <Badge key={keyword} tone="accent">{keyword}</Badge>)}
                  </div>
                </Field>
              ) : null}

              {draft.cities && draft.cities.length > 0 ? (
                <Field label="推荐城市" hint="城市码需要对照表，请到「投递配置」页选择">
                  <div style={{ display: 'flex', gap: 6, flexWrap: 'wrap' }}>
                    {draft.cities.map((city) => <Badge key={city} tone="neutral">{city}</Badge>)}
                  </div>
                </Field>
              ) : null}
            </div>
          )}
        </Card>
      </div>

      <Card
        title="简历评估"
        actions={evaluation ? (
          <div style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
            <Button onClick={evaluate} disabled={busy !== undefined} icon="refresh">
              {evaluating ? '评估中…' : '重新评估'}
            </Button>
            <Button tone="primary" icon="export" onClick={downloadReport} disabled={evaluating}>
              导出 HTML 报告
            </Button>
          </div>
        ) : undefined}
        compact
      >
        {evaluating ? (
          <div style={{ display: 'flex', flexDirection: 'column', gap: tokens.space(3) }}>
            <div style={{ display: 'flex', alignItems: 'center', gap: 8, fontSize: tokens.font.sm, color: tokens.color.textMuted }}>
              <Badge tone="accent">AI 评估中</Badge>
              <span>正在逐条阅读简历、对照评分维度，通常需要 10-30 秒，请不要关闭面板。</span>
            </div>
            <Skeleton height={24} width="40%" />
            <Skeleton height={12} />
            <Skeleton height={12} width="85%" />
            <Skeleton height={12} width="70%" />
          </div>
        ) : evalError ? (
          <ErrorState message={evalError} onRetry={fileName ? evaluate : undefined} />
        ) : !evaluation ? (
          <Empty
            title="还没有评估结果"
            hint={fileName
              ? `已就绪：${fileName}。点击「AI 评估打分」，AI 会给总分、分项评价和修改建议。`
              : '先导入一份简历，再让 AI 打分。评估会消耗 1 次大模型调用。'}
            action={(
              <Button icon="upload" onClick={() => inputRef.current?.click()}>
                {fileName ? '换一份简历' : '选择文件'}
              </Button>
            )}
          />
        ) : (
          <div style={{ display: 'flex', flexDirection: 'column', gap: tokens.space(4) }}>
            <div style={{ display: 'flex', alignItems: 'flex-end', gap: 12, flexWrap: 'wrap' }}>
              <div style={{ display: 'flex', alignItems: 'baseline', gap: 6 }}>
                <span style={{ fontSize: 42, lineHeight: 1, fontWeight: 700, color: scoreColor(evaluation.score) }}>
                  {evaluation.score}
                </span>
                <span style={{ fontSize: tokens.font.sm, color: tokens.color.textMuted }}>/ 100</span>
              </div>
              <Badge tone={scoreTone(evaluation.score)}>{evaluation.level || '—'}</Badge>
              <div style={{ flex: '1 1 240px', minWidth: 200, fontSize: tokens.font.sm, color: tokens.color.textMuted }}>
                {evaluation.summary || '（模型没有给出总评）'}
              </div>
              {evaluation.generatedAt ? (
                <span style={{ fontSize: tokens.font.xs, color: tokens.color.textFaint }}>{evaluation.generatedAt}</span>
              ) : null}
            </div>

            {evaluation.dimensions.length > 0 ? (
              <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(220px, 1fr))', gap: tokens.space(3) }}>
                {evaluation.dimensions.map((dimension) => (
                  <div key={dimension.name}>
                    <div style={{ display: 'flex', justifyContent: 'space-between', fontSize: tokens.font.sm }}>
                      <span>{dimension.name}</span>
                      <strong style={{ color: scoreColor(dimension.score) }}>{dimension.score}</strong>
                    </div>
                    <div style={{ height: 6, marginTop: 5, borderRadius: 999, background: tokens.color.surfaceAlt }}>
                      <div style={{
                        width: `${clampScore(dimension.score)}%`,
                        height: '100%',
                        borderRadius: 999,
                        background: scoreColor(dimension.score),
                      }} />
                    </div>
                    {dimension.comment ? (
                      <div style={{ marginTop: 5, fontSize: tokens.font.xs, color: tokens.color.textMuted }}>
                        {dimension.comment}
                      </div>
                    ) : null}
                  </div>
                ))}
              </div>
            ) : null}

            <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(240px, 1fr))', gap: tokens.space(3) }}>
              <ListBlock title="优势" tone="success" items={evaluation.strengths} />
              <ListBlock title="待改进" tone="warning" items={evaluation.issues} />
              <ListBlock title="修改建议" tone="accent" items={evaluation.suggestions} />
            </div>

            {(evaluation.keywords.hit.length > 0 || evaluation.keywords.missing.length > 0) ? (
              <div>
                <div style={{ fontSize: tokens.font.sm, fontWeight: 600, color: tokens.color.textMuted, marginBottom: 6 }}>
                  关键词
                </div>
                <div style={{ display: 'flex', gap: 6, flexWrap: 'wrap' }}>
                  {evaluation.keywords.hit.map((keyword) => (
                    <Badge key={`hit-${keyword}`} tone="success">{keyword}</Badge>
                  ))}
                  {evaluation.keywords.missing.map((keyword) => (
                    <Badge key={`miss-${keyword}`} tone="warning">缺 {keyword}</Badge>
                  ))}
                </div>
              </div>
            ) : null}

            {evaluation.truncated ? (
              <div style={{ fontSize: tokens.font.xs, color: tokens.color.textFaint }}>
                简历较长，评估只覆盖了前 8000 字。
              </div>
            ) : null}
          </div>
        )}
      </Card>

      <Card
        title="按 JD 定制简历"
        actions={(
          <div style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
            {tailorNotice ? <Badge tone="success">{tailorNotice}</Badge> : null}
            <Button
              tone="primary"
              icon="check"
              onClick={tailor}
              disabled={tailoring || busy !== undefined || !api || !fileName}
            >
              {tailoring ? '生成中…' : tailored ? '重新生成' : '生成定制简历'}
            </Button>
          </div>
        )}
        compact
      >
        <div style={{ display: 'flex', flexDirection: 'column', gap: tokens.space(3) }}>
          <div style={{
            padding: '10px 12px',
            borderRadius: tokens.radius.md,
            border: `1px solid ${autoState?.enabled ? tokens.color.accent : tokens.color.border}`,
            background: autoState?.enabled ? tokens.color.accentSoft : tokens.color.surface,
            display: 'flex',
            flexDirection: 'column',
            gap: tokens.space(2),
          }}>
            <div style={{ display: 'flex', alignItems: 'flex-start', gap: 12 }}>
              <div style={{ flex: 1, minWidth: 0 }}>
                <div style={{ display: 'flex', alignItems: 'center', gap: 8, fontWeight: 600, fontSize: tokens.font.sm }}>
                  HR 要简历时自动生成
                  <Badge tone="neutral">仅 Boss</Badge>
                  {autoState?.scanning ? <Badge tone="accent">扫描中</Badge> : null}
                </div>
                <div style={{ marginTop: 4, fontSize: tokens.font.xs, color: tokens.color.textMuted, lineHeight: 1.5 }}>
                  每 5 分钟扫描 Boss 聊天，识别“发一份简历 / 附件简历”等请求，自动生成并在这里提醒你；不会自动发送。
                  自动生成使用最近导入简历的纯文本（导入时已保存在本机数据库），可在下方清除。
                </div>
                {autoState ? (
                  <div style={{ marginTop: 6, fontSize: tokens.font.xs, color: tokens.color.textMuted, lineHeight: 1.5 }}>
                    {autoState.hasProfile
                      ? `已保存：${autoState.profileFilename ?? '简历'}${autoState.profileUpdatedAt ? ' · ' + autoState.profileUpdatedAt : ''}`
                      : '尚未保存简历文本'}
                    {' · '}今日 {autoState.todayGenerated}/{autoState.dailyLimit}
                    {autoState.lastScanAt ? ` · 最近扫描 ${autoState.lastScanAt}` : ''}
                    {autoState.lastScanMessage ? ` · ${autoState.lastScanMessage}` : ''}
                  </div>
                ) : null}
              </div>
              <Toggle
                checked={Boolean(autoState?.enabled)}
                onChange={toggleAuto}
                label="HR 要简历时自动生成"
              />
            </div>
            <div style={{ display: 'flex', gap: 8, flexWrap: 'wrap', alignItems: 'center' }}>
              <Button icon="refresh" onClick={scanNow} disabled={autoBusy || !autoState?.enabled}>
                立即扫描
              </Button>
              {autoState?.hasProfile ? (
                <Button onClick={clearAutoProfile} disabled={autoBusy}>清除已保存简历</Button>
              ) : null}
              {autoState && !autoState.browserReady ? (
                <span style={{ fontSize: tokens.font.xs, color: tokens.color.textFaint }}>
                  Boss 浏览器未启动，扫描时会自动拉起
                </span>
              ) : null}
            </div>
            {autoError ? <ErrorState message={autoError} /> : null}
            {autoNotice ? (
              <div style={{ fontSize: tokens.font.xs, color: tokens.color.success }}>{autoNotice}</div>
            ) : null}
            {autoState?.results && autoState.results.length > 0 ? (
              <div style={{ display: 'flex', flexDirection: 'column', gap: 6 }}>
                <div style={{ ...tailoredSectionTitle, marginBottom: 0 }}>自动生成结果</div>
                {autoState.results.slice(0, 6).map((result) => (
                  <div key={result.id} style={{
                    display: 'flex',
                    alignItems: 'center',
                    gap: 8,
                    padding: '6px 8px',
                    border: `1px solid ${tokens.color.border}`,
                    borderRadius: tokens.radius.sm,
                    background: tokens.color.surface,
                  }}>
                    <div style={{ flex: 1, minWidth: 0 }}>
                      <div style={{ fontSize: tokens.font.sm, fontWeight: 600, color: tokens.color.text }}>
                        {[result.company, result.jobName].filter(Boolean).join(' · ') || '未命名岗位'}
                      </div>
                      <div style={{
                        fontSize: tokens.font.xs,
                        color: result.status === 'failed' ? tokens.color.danger : tokens.color.textMuted,
                        whiteSpace: 'nowrap',
                        overflow: 'hidden',
                        textOverflow: 'ellipsis',
                      }}>
                        {result.status === 'failed'
                          ? (result.error || '生成失败')
                          : `已生成 · ${result.createdAt ?? ''}`}
                      </div>
                    </div>
                    {result.status === 'failed' ? (
                      <Button icon="refresh" onClick={() => retryAuto(result.id)} disabled={autoBusy}>重试</Button>
                    ) : (
                      <>
                        {result.hasDocx ? (
                          <Button icon="export" onClick={() => downloadAuto(result.id, 'docx')} disabled={autoBusy}>
                            DOCX
                          </Button>
                        ) : null}
                        {result.hasPdf ? (
                          <Button icon="export" onClick={() => downloadAuto(result.id, 'pdf')} disabled={autoBusy}>
                            PDF
                          </Button>
                        ) : null}
                      </>
                    )}
                  </div>
                ))}
              </div>
            ) : null}
          </div>

          <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: tokens.space(3) }}>
            <Field label="目标岗位（可选）">
              <Input
                value={jobTitle}
                placeholder="如：大模型算法工程师"
                onChange={(event) => { setJobTitle(event.target.value); setTailorError(undefined) }}
              />
            </Field>
            <Field label="公司（可选）">
              <Input
                value={company}
                placeholder="如：字节跳动"
                onChange={(event) => { setCompany(event.target.value); setTailorError(undefined) }}
              />
            </Field>
          </div>

          <Field
            label="目标 JD"
            hint="从招聘网站复制完整岗位描述；AI 只基于刚导入的简历改写，不编造经历"
          >
            <Textarea
              value={jd}
              rows={6}
              placeholder="粘贴岗位职责、任职要求、加分项…"
              onChange={(event) => { setJd(event.target.value); setTailorError(undefined) }}
            />
          </Field>

          <div style={{ fontSize: tokens.font.xs, color: tokens.color.textMuted }}>
            一次生成会消耗一次较大的模型调用（输出约 1-2k tokens）。右侧「AI 修改说明」只给你核对，不会写进导出的简历。
          </div>

          {tailoring ? (
            <Skeleton height={200} />
          ) : tailorError ? (
            <ErrorState message={tailorError} onRetry={tailor} />
          ) : !tailored ? (
            <Empty
              title="还没有定制结果"
              hint={fileName
                ? `已就绪：${fileName}。粘贴 JD 后点击「生成定制简历」，生成后可下载 DOCX / PDF。`
                : '先导入一份简历，再按 JD 定制。'}
              action={(
                <Button icon="upload" onClick={() => inputRef.current?.click()}>
                  选择简历
                </Button>
              )}
            />
          ) : (
            <div style={{ display: 'flex', flexDirection: 'column', gap: tokens.space(3) }}>
              <div style={{ display: 'flex', alignItems: 'flex-end', gap: 10, flexWrap: 'wrap' }}>
                <div style={{ fontSize: tokens.font.xl, fontWeight: 700 }}>{tailored.name || '个人简历'}</div>
                {tailored.title ? <Badge tone="accent">{tailored.title}</Badge> : null}
                {tailored.contact ? (
                  <span style={{ fontSize: tokens.font.xs, color: tokens.color.textMuted }}>{tailored.contact}</span>
                ) : null}
                <Spacer />
                <Button icon="export" onClick={() => downloadTailored('docx')} disabled={exporting !== undefined}>
                  {exporting === 'docx' ? '导出中…' : '下载 DOCX'}
                </Button>
                <Button
                  tone="primary"
                  icon="export"
                  onClick={() => downloadTailored('pdf')}
                  disabled={exporting !== undefined}
                >
                  {exporting === 'pdf' ? '导出中…' : '下载 PDF'}
                </Button>
              </div>

              {tailored.summary ? (
                <div>
                  <div style={tailoredSectionTitle}>核心摘要</div>
                  <div style={readonlyBox(120)}>{tailored.summary}</div>
                </div>
              ) : null}

              {tailored.skills && tailored.skills.length > 0 ? (
                <div>
                  <div style={tailoredSectionTitle}>技能</div>
                  <div style={{ display: 'flex', gap: 6, flexWrap: 'wrap' }}>
                    {tailored.skills.map((skill) => <Badge key={skill} tone="neutral">{skill}</Badge>)}
                  </div>
                </div>
              ) : null}

              {tailored.projects && tailored.projects.length > 0 ? (
                <div>
                  <div style={tailoredSectionTitle}>项目经历</div>
                  {tailored.projects.map((project, index) => (
                    <div key={`${project.name ?? 'project'}-${index}`} style={{ marginTop: 6 }}>
                      <div style={{ fontSize: tokens.font.sm, fontWeight: 600 }}>
                        {[project.name, project.role, project.period].filter(Boolean).join(' · ')}
                      </div>
                      <ul style={{ margin: '4px 0 0', paddingLeft: 18, fontSize: tokens.font.sm, color: tokens.color.textMuted }}>
                        {(project.bullets ?? []).map((bullet, bulletIndex) => (
                          <li key={bulletIndex}>{bullet}</li>
                        ))}
                      </ul>
                    </div>
                  ))}
                </div>
              ) : null}

              {tailored.experience && tailored.experience.length > 0 ? (
                <div>
                  <div style={tailoredSectionTitle}>工作 / 实习经历</div>
                  {tailored.experience.map((item, index) => (
                    <div key={`${item.company ?? 'company'}-${index}`} style={{ marginTop: 6 }}>
                      <div style={{ fontSize: tokens.font.sm, fontWeight: 600 }}>
                        {[item.company, item.role, item.period].filter(Boolean).join(' · ')}
                      </div>
                      <ul style={{ margin: '4px 0 0', paddingLeft: 18, fontSize: tokens.font.sm, color: tokens.color.textMuted }}>
                        {(item.bullets ?? []).map((bullet, bulletIndex) => (
                          <li key={bulletIndex}>{bullet}</li>
                        ))}
                      </ul>
                    </div>
                  ))}
                </div>
              ) : null}

              {tailored.education && tailored.education.length > 0 ? (
                <div>
                  <div style={tailoredSectionTitle}>教育经历</div>
                  {tailored.education.map((item, index) => (
                    <div key={`${item.school ?? 'school'}-${index}`} style={{ fontSize: tokens.font.sm, color: tokens.color.textMuted }}>
                      {[item.school, item.major, item.degree, item.period].filter(Boolean).join(' · ')}
                    </div>
                  ))}
                </div>
              ) : null}

              {tailored.notes && tailored.notes.length > 0 ? (
                <div style={{
                  padding: '8px 10px',
                  borderRadius: tokens.radius.md,
                  border: `1px solid ${tokens.color.border}`,
                  background: tokens.color.surface,
                  fontSize: tokens.font.xs,
                  color: tokens.color.textMuted,
                }}>
                  <div style={{ fontWeight: 600, marginBottom: 4, color: tokens.color.text }}>
                    AI 修改说明（不会写入简历）
                  </div>
                  <ul style={{ margin: 0, paddingLeft: 18 }}>
                    {tailored.notes.map((note, index) => <li key={index}>{note}</li>)}
                  </ul>
                </div>
              ) : null}
            </div>
          )}
        </div>
      </Card>

      <Card
        title="简历长图"
        actions={imageResult ? (
          <div style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
            <Button icon="refresh" onClick={generateImage} disabled={imaging || busy !== undefined}>
              {imaging ? '生成中…' : '重新生成'}
            </Button>
            <Button tone="primary" icon="export" onClick={downloadLongImage} disabled={imaging}>
              下载长图
            </Button>
          </div>
        ) : undefined}
        compact
      >
        {imaging ? (
          <div style={{ display: 'flex', flexDirection: 'column', gap: tokens.space(3) }}>
            <div style={{ display: 'flex', alignItems: 'center', gap: 8, fontSize: tokens.font.sm, color: tokens.color.textMuted }}>
              <Badge tone="accent">生成长图中</Badge>
              <span>正在把简历排成 1080 宽的长图并写入 Boss 图片简历，通常 3-10 秒。</span>
            </div>
            <Skeleton height={220} />
          </div>
        ) : imageError ? (
          <ErrorState message={imageError} onRetry={fileName ? generateImage : undefined} />
        ) : !imageResult ? (
          <Empty
            title="还没有生成长图"
            hint={fileName
              ? `已就绪：${fileName}。生成后会自动写入 Boss 图片简历，投递时勾选「发送图片简历」就会发这张图。`
              : '先导入一份简历，再生成。'}
            action={(
              <Button icon="upload" onClick={generateImage} disabled={!fileName || busy !== undefined}>
                生成长图并同步到 Boss
              </Button>
            )}
          />
        ) : (
          <div style={{ display: 'flex', gap: tokens.space(4), alignItems: 'flex-start', flexWrap: 'wrap' }}>
            <img
              src={`${api?.baseUrl ?? ''}${imageResult.image.previewUrl}?t=${imageResult.image.updatedAt ?? imageResult.image.size}`}
              alt="简历长图预览"
              style={{
                width: 220,
                maxHeight: 420,
                objectFit: 'contain',
                objectPosition: 'top',
                border: `1px solid ${tokens.color.border}`,
                borderRadius: tokens.radius.md,
                background: '#ffffff',
              }}
            />
            <div style={{ flex: '1 1 260px', minWidth: 240, display: 'flex', flexDirection: 'column', gap: 10 }}>
              <div style={{ display: 'flex', gap: 6, flexWrap: 'wrap' }}>
                <Badge tone="success">已同步到 Boss 图片简历</Badge>
                <Badge tone="neutral">{imageResult.image.width} × {imageResult.image.height}</Badge>
                <Badge tone="neutral">{formatBytes(imageResult.image.size)}</Badge>
                {imageResult.image.truncated ? <Badge tone="warning">过长已截断</Badge> : null}
              </div>
              <div style={{ fontSize: tokens.font.sm, color: tokens.color.textMuted }}>
                投递时只要在「投递配置 → Boss 直聘」里勾选「发送图片简历」，就会发送这张长图；
                不需要再去手动上传一次。
              </div>
              <div style={{ fontSize: tokens.font.xs, color: tokens.color.textFaint }}>
                白底长图、手机查看清晰；如需调整文字，先在下方「解析草稿」里改，再回来重新生成。
              </div>
            </div>
          </div>
        )}
      </Card>

      <div style={{ display: 'flex', gap: 6, alignItems: 'center', fontSize: tokens.font.xs, color: tokens.color.textFaint }}>
        <Icon name="alert" size={12} />
        解析与评估使用你在「设置」里配置的大模型接口；长图由后端本地渲染，不上传第三方服务。简历只抽纯文本、不保存原始文件；纯文本与解析草稿保存在本机数据库，下次打开可直接继续，原文不会进日志。
      </div>
    </div>
  )
}

/** One component column in the evaluation card. */
function ListBlock({
  title,
  tone,
  items,
}: {
  title: string
  tone: 'success' | 'warning' | 'accent'
  items: string[]
}): React.ReactElement | null {
  if (items.length === 0) return null
  return (
    <div style={{
      padding: '10px 12px',
      borderRadius: tokens.radius.md,
      border: `1px solid ${tokens.color.border}`,
      background: tokens.color.surface,
    }}>
      <div style={{ marginBottom: 6 }}><Badge tone={tone}>{title}</Badge></div>
      <ul style={{ margin: 0, paddingLeft: 18, display: 'flex', flexDirection: 'column', gap: 4 }}>
        {items.map((item) => (
          <li key={item} style={{ fontSize: tokens.font.sm, color: tokens.color.text }}>{item}</li>
        ))}
      </ul>
    </div>
  )
}

/** `1234567` → `1.2 MB`; used for the generated long image. */
function formatBytes(value: number | undefined): string {
  const bytes = Number(value ?? 0)
  if (bytes < 1024) return `${bytes} B`
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(0)} KB`
  return `${(bytes / (1024 * 1024)).toFixed(1)} MB`
}

function clampScore(value: number): number {
  if (!Number.isFinite(value)) return 0
  return Math.min(100, Math.max(0, value))
}

function scoreColor(value: number): string {
  const score = clampScore(value)
  if (score >= 85) return tokens.color.success
  if (score >= 70) return tokens.color.accent
  if (score >= 60) return tokens.color.warning
  return tokens.color.danger
}

function scoreTone(value: number): 'success' | 'accent' | 'warning' | 'danger' {
  const score = clampScore(value)
  if (score >= 85) return 'success'
  if (score >= 70) return 'accent'
  if (score >= 60) return 'warning'
  return 'danger'
}

/** Read-only block used for the current profile previews. */
function readonlyBox(maxHeight: number): React.CSSProperties {
  return {
    padding: '6px 9px',
    borderRadius: tokens.radius.md,
    border: `1px solid ${tokens.color.border}`,
    background: tokens.color.surface,
    maxHeight,
    overflow: 'auto',
    fontSize: tokens.font.sm,
    whiteSpace: 'pre-wrap',
  }
}

/** Escape model-provided text before dropping it into the exported HTML. */
function escapeHtml(value: string): string {
  return value
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
    .replace(/'/g, '&#39;')
}

/**
 * Standalone report. Deliberately inline-styled with fixed light colors: the
 * file is opened outside the DSH panel, so it must not depend on theme vars.
 */
function buildReportHtml(evaluation: ResumeEvaluation, fileName?: string): string {
  const dimensions = evaluation.dimensions.map((dimension) => `
      <div class="dim">
        <div class="dim-head"><span>${escapeHtml(dimension.name)}</span><strong>${clampScore(dimension.score)}</strong></div>
        <div class="bar"><i style="width:${clampScore(dimension.score)}%;background:${scoreColor(dimension.score)}"></i></div>
        ${dimension.comment ? `<p class="muted">${escapeHtml(dimension.comment)}</p>` : ''}
      </div>`).join('')

  const block = (title: string, items: string[], accent: string): string => items.length === 0 ? '' : `
      <section class="block">
        <h3><span class="dot" style="background:${accent}"></span>${escapeHtml(title)}</h3>
        <ul>${items.map((item) => `<li>${escapeHtml(item)}</li>`).join('')}</ul>
      </section>`

  const keywords = [...evaluation.keywords.hit.map((keyword) => `<span class="tag ok">${escapeHtml(keyword)}</span>`),
    ...evaluation.keywords.missing.map((keyword) => `<span class="tag miss">缺 ${escapeHtml(keyword)}</span>`)].join('')

  return `<!doctype html>
<html lang="zh-CN">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>简历评估报告 · ${evaluation.score} 分</title>
<style>
  :root { color-scheme: light; }
  * { box-sizing: border-box; }
  body { margin: 0; padding: 40px 20px; background: #f5f6f8; color: #1a1f2b;
         font: 14px/1.65 -apple-system, BlinkMacSystemFont, "Segoe UI", "PingFang SC", "Microsoft YaHei", sans-serif; }
  main { max-width: 760px; margin: 0 auto; background: #fff; border-radius: 14px; padding: 36px 40px;
         box-shadow: 0 2px 16px rgba(16,24,40,.07); }
  header { border-bottom: 1px solid #e6e8ec; padding-bottom: 18px; margin-bottom: 24px; }
  h1 { margin: 0 0 6px; font-size: 20px; letter-spacing: .2px; }
  .sub { color: #6b7280; font-size: 12px; }
  .score-row { display: flex; align-items: flex-end; gap: 14px; flex-wrap: wrap; margin-bottom: 10px; }
  .score { font-size: 54px; line-height: 1; font-weight: 700; }
  .score small { font-size: 14px; color: #9aa3af; font-weight: 400; }
  .level { padding: 2px 10px; border-radius: 999px; font-size: 12px; background: #eef2ff; color: #2f6feb; }
  .summary { color: #4b5563; margin: 4px 0 0; }
  .grid { display: grid; grid-template-columns: repeat(auto-fit, minmax(220px, 1fr)); gap: 18px; margin: 24px 0; }
  .dim-head { display: flex; justify-content: space-between; font-size: 13px; margin-bottom: 5px; }
  .bar { height: 6px; border-radius: 999px; background: #eef0f3; overflow: hidden; }
  .bar i { display: block; height: 100%; border-radius: 999px; }
  .muted { color: #9aa3af; font-size: 11px; margin: 5px 0 0; }
  .block { border: 1px solid #e6e8ec; border-radius: 10px; padding: 14px 16px; margin-top: 12px; }
  .block h3 { margin: 0 0 8px; font-size: 13px; display: flex; align-items: center; gap: 7px; }
  .dot { width: 7px; height: 7px; border-radius: 50%; display: inline-block; }
  .block ul { margin: 0; padding-left: 18px; }
  .block li { margin: 4px 0; }
  .tags { margin-top: 18px; display: flex; gap: 7px; flex-wrap: wrap; }
  .tag { font-size: 11px; padding: 2px 9px; border-radius: 999px; }
  .tag.ok { background: #e8f5ee; color: #2e7d5b; }
  .tag.miss { background: #fdf3e2; color: #a9761c; }
  footer { margin-top: 26px; padding-top: 14px; border-top: 1px solid #e6e8ec; color: #9aa3af; font-size: 11px; }
  @media print { body { background: #fff; padding: 0; } main { box-shadow: none; border-radius: 0; padding: 0; } }
</style>
</head>
<body>
<main>
  <header>
    <h1>简历评估报告</h1>
    <div class="sub">${fileName ? `文件：${escapeHtml(fileName)} · ` : ''}生成时间：${escapeHtml(evaluation.generatedAt ?? new Date().toLocaleString('zh-CN'))}</div>
  </header>
  <div class="score-row">
    <div class="score" style="color:${scoreColor(evaluation.score)}">${evaluation.score}<small> / 100</small></div>
    <span class="level">${escapeHtml(evaluation.level || '—')}</span>
  </div>
  <p class="summary">${escapeHtml(evaluation.summary || '')}</p>
  ${dimensions ? `<div class="grid">${dimensions}</div>` : ''}
  ${block('优势', evaluation.strengths, '#2e7d5b')}
  ${block('待改进', evaluation.issues, '#b4801f')}
  ${block('修改建议', evaluation.suggestions, '#2f6feb')}
  ${keywords ? `<div class="tags">${keywords}</div>` : ''}
  <footer>本报告由 dsh-get-jobs 调用你配置的大模型生成，仅供参考，不构成录用承诺。 · mattan</footer>
</main>
</body>
</html>`
}
