/**
 * Browser-side API layer. The panel is same-origin with the host, so the plugin
 * status route is always reachable; the Get Jobs backend itself is called
 * cross-origin on loopback (its controllers allow `*`).
 * @module dsh-get-jobs/client/api
 */

/** Platforms the backend exposes. */
export type Platform = 'boss' | 'liepin' | '51job' | 'zhilian'

/** Platform metadata used by tabs and labels. */
export const PLATFORMS: Array<{ id: Platform; label: string; maintained: boolean }> = [
  { id: 'boss', label: 'Boss直聘', maintained: true },
  { id: 'liepin', label: '猎聘', maintained: true },
  { id: '51job', label: '51job', maintained: false },
  { id: 'zhilian', label: '智联招聘', maintained: false },
]

/** Plugin health payload. */
export interface HealthPayload {
  plugin: string
  baseUrl: string
  reachable: boolean
  state: string
  managed: boolean
  pid?: number
  message: string
}

/** One platform's runtime status. */
export interface PlatformStatus {
  isRunning?: boolean
  isLoggedIn?: boolean
  success?: boolean
}

/** KPI block returned by the stats endpoints. */
export interface StatsPayload {
  kpi?: Record<string, number>
  charts?: Record<string, Array<{ name?: string; label?: string; value?: number }>>
}

/** One selectable value (raw code + display name). */
export interface Option {
  name: string
  code: string
}

/** Platform config plus the option tables that make the codes usable. */
export interface ConfigBundle {
  config: Record<string, unknown>
  options: Record<string, Option[]>
}

/** Result of asking the backend to open a platform's login page. */
export interface LoginTrigger {
  platform: string
  accepted: boolean
  message: string
}

/** Login state of one platform. */
export interface LoginState {
  platform: string
  isLoggedIn: boolean
  initialized: boolean
  opening: boolean
}

/** One AI usage bucket (today or current run). */
export interface AiUsageBucket {
  calls: number
  promptTokens: number
  completionTokens: number
  totalTokens: number
}

/** AI usage plus the budget limits that produced it. */
export interface AiUsage {
  today: AiUsageBucket & { day?: string }
  run: AiUsageBucket
  limits: {
    run: number
    daily: number
    maxTokens: number
    disableThinking: boolean
    /** `off` = 关闭思考（最省），`auto` = 模型默认，`high` = 深度思考（最贵）。 */
    thinkingMode?: 'off' | 'auto' | 'high'
    greetingPool: boolean
    greetingBatch: number
  }
  model?: string
  thinkingSwitchSupported?: boolean
}

/** One platform's daily delivery quota row. */
export interface DeliveryQuotaPlatform {
  delivered: number
  /** 0 = 该平台不单独限制，只受合计目标约束。 */
  target: number
  /** -1 = 不限。 */
  remaining: number
  reached: boolean
}

/**
 * Today's delivery quota snapshot (`GET /api/delivery/quota`).
 *
 * 两级配额：`target` 是所有平台加起来的合计上限，`platforms[x].target` 是单平台上限，
 * 任一到达后端就会自动停投。
 */
export interface DeliveryQuota {
  day: string
  target: number
  delivered: number
  remaining: number
  reached: boolean
  byPlatform: Record<string, number>
  platforms?: Partial<Record<Platform, DeliveryQuotaPlatform>>
  /** 允许投递的时间段，如 `09:00 - 23:00`；空串表示全天。 */
  workHours: string
  inWorkHours: boolean
  /** 今日「没投出去」的统计。 */
  failures?: {
    total: number
    /** 有详情页 URL、可以重试的条数。 */
    retryable?: number
    byReason: Array<{ reason: string; count: number }>
  }
  /** 本次运行是否先重试今日失败岗位。 */
  retryFailed?: boolean
  /** 公司冷却天数，0 = 未启用。 */
  companyCooldownDays?: number
  /** 触发安全校验后的冷却状态。 */
  cooldown?: {
    active: boolean
    until: string
    remainingMinutes: number
    minutes: number
    reason: string
  }
  serverTime?: string
}

/** 数据概览（`GET /api/data/summary`）。 */
export interface DataSummary {
  /** 当前账号标签，空串表示没设。 */
  accountLabel: string
  jobs: number
  delivered: number
  filtered: number
  failures: number
  deliveryDays: number
  usageDays: number
  byTable: Record<string, number>
}

/** 每日汇报的设置与预览（`GET /api/delivery/report`）。 */
export interface DailyReportState {
  enabled: boolean
  /** `HH:mm`。 */
  time: string
  lastSent: string
  lastLabel: string
  hookConfigured: boolean
  pastTodayPoint: boolean
  /** 后端拼好的汇报正文，面板直接展示。 */
  preview: string
}

/** One scoring dimension in a resume evaluation. */
export interface ResumeDimension {
  name: string
  score: number
  comment: string
}

/** Structured resume evaluation returned by the backend. */
export interface ResumeEvaluation {
  score: number
  level: string
  summary: string
  dimensions: ResumeDimension[]
  strengths: string[]
  issues: string[]
  suggestions: string[]
  keywords: { hit: string[]; missing: string[] }
  generatedAt?: string
  truncated?: boolean
}

/**
 * The resume text last imported on this machine (`GET /api/resume/profile`).
 *
 * `draft` / `meta` come from the parse step, so reopening the panel can restore
 * the card content without another model call. The full text stays server-side
 * and is used by evaluate / tailor / image when no file is uploaded.
 */
export interface SavedResumeProfile {
  exists: boolean
  filename?: string
  chars?: number
  updatedAt?: string
  draft?: Record<string, unknown>
  meta?: Record<string, unknown>
}

/** Long image rendered from a resume and saved as the Boss resume image. */
export interface ResumeImageResult {
  image: {
    width: number
    height: number
    format: string
    fontSize?: number
    size: number
    contentType: string
    previewUrl: string
    truncated?: boolean
    updatedAt?: number
  }
  meta?: Record<string, unknown>
  savedToBoss: boolean
}

/** One project block in a JD-tailored resume. */
export interface TailoredResumeProject {
  name?: string
  role?: string
  period?: string
  bullets?: string[]
}

/** One experience block in a JD-tailored resume. */
export interface TailoredResumeExperience {
  company?: string
  role?: string
  period?: string
  bullets?: string[]
}

/** One education block in a JD-tailored resume. */
export interface TailoredResumeEducation {
  school?: string
  major?: string
  degree?: string
  period?: string
}

/**
 * Structured one-page resume returned by `POST /api/resume/tailor`.
 *
 * `notes` is for the user only (what changed, which JD keywords had no evidence)
 * and is never rendered into the exported DOCX/PDF.
 */
export interface TailoredResume {
  name?: string
  title?: string
  contact?: string
  summary?: string
  skills?: string[]
  projects?: TailoredResumeProject[]
  experience?: TailoredResumeExperience[]
  education?: TailoredResumeEducation[]
  keywords?: string[]
  notes?: string[]
}

/** One auto-generated tailored resume shown in the resume page. */
export interface AutoTailorResult {
  id: number
  company?: string
  jobName?: string
  status?: string
  error?: string
  createdAt?: string
  hasDocx?: boolean
  hasPdf?: boolean
}

/** State of the "HR asks for resume -> auto tailor" watcher. */
export interface AutoTailorState {
  enabled: boolean
  hasProfile: boolean
  profileFilename?: string
  profileChars?: number
  profileUpdatedAt?: string
  dailyLimit: number
  todayGenerated: number
  lastScanAt?: string
  lastScanMessage?: string
  lastScanDetected?: number
  lastScanGenerated?: number
  scanning?: boolean
  browserReady?: boolean
  results: AutoTailorResult[]
}

/** Metadata for the uploaded Boss resume image. */
export interface ResumeImageMeta {
  exists: boolean
  fileName?: string
  contentType?: string
  size?: number
  updatedAt?: number
  previewUrl?: string
}

/** Paged job rows. */
export interface PagedJobs {
  items: Array<Record<string, unknown>>
  total: number
  page: number
  size: number
}

/** Result of one backend call, normalized for the UI. */
export class ApiError extends Error {
  constructor(message: string, readonly detail?: string) {
    super(message)
    this.name = 'ApiError'
  }
}

/** Fetch the plugin's own status route. */
export async function fetchHealth(): Promise<HealthPayload> {
  const response = await fetch('/dsh-get-jobs/health', { headers: { accept: 'application/json' } })
  if (!response.ok) throw new ApiError(`插件状态接口返回 ${response.status}`)
  return await response.json() as HealthPayload
}

/** JSON client bound to one backend base URL. */
export class JobsApi {
  constructor(public baseUrl: string) {}

  private async call<T>(method: string, path: string, body?: unknown): Promise<T> {
    let response: Response
    try {
      response = await fetch(`${this.baseUrl}${path}`, {
        method,
        headers: body === undefined ? { accept: 'application/json' } : { accept: 'application/json', 'content-type': 'application/json' },
        body: body === undefined ? undefined : JSON.stringify(body),
      })
    } catch {
      throw new ApiError('无法连接后端', '后端进程可能未启动，或端口被占用')
    }
    const text = await response.text()
    let parsed: unknown
    try {
      parsed = text ? JSON.parse(text) : undefined
    } catch {
      parsed = text
    }
    if (!response.ok) {
      const record = (parsed ?? {}) as Record<string, unknown>
      const serverMessage = typeof record['message'] === 'string' ? record['message'] : ''
      // Spring 的默认错误体里没有 message，只有 status/error/path。
      // 只显示"请求失败（400）"没法排查，这里至少把方法和路径带出来。
      const message = serverMessage || `${method} ${path} 返回 ${response.status}`
      throw new ApiError(message, response.statusText)
    }
    return parsed as T
  }

  /** Runtime status for one platform. */
  status(platform: Platform): Promise<PlatformStatus> {
    return this.call<PlatformStatus>('GET', `/api/${platform}/status`)
  }

  /**
   * Read one platform's configuration row together with its option tables.
   *
   * All four controllers return `{config, options}`. The options matter: fields
   * like `cityCode` / `salary` / `degree` store numeric codes, so a plain text
   * box would be unusable — the UI has to render them as pickers.
   */
  async config(platform: Platform): Promise<ConfigBundle> {
    const raw = await this.call<Record<string, unknown>>('GET', `/api/${platform}/config`)
    const config = (raw['config'] as Record<string, unknown>) ?? raw
    const options = (raw['options'] as Record<string, Option[]>) ?? {}
    return { config, options }
  }

  /** Selectively update one platform's configuration. */
  saveConfig(platform: Platform, patch: Record<string, unknown>): Promise<unknown> {
    return this.call('PUT', `/api/${platform}/config`, patch)
  }

  /** Start or stop a delivery run. */
  run(platform: Platform, action: 'start' | 'stop'): Promise<Record<string, unknown>> {
    return this.call<Record<string, unknown>>('POST', `/api/${platform}/${action}`)
  }

  /** Delivery KPIs and buckets. */
  stats(platform: Platform, query: Record<string, string | number> = {}): Promise<StatsPayload> {
    const suffix = Object.entries(query)
      .filter(([, value]) => value !== '' && value !== undefined)
      .map(([key, value]) => `${encodeURIComponent(key)}=${encodeURIComponent(String(value))}`)
      .join('&')
    return this.call<StatsPayload>('GET', `/api/${platform}/stats${suffix ? `?${suffix}` : ''}`)
  }

  /** Paged job rows. */
  jobs(platform: Platform, query: Record<string, string | number> = {}): Promise<PagedJobs> {
    const suffix = Object.entries(query)
      .filter(([, value]) => value !== '' && value !== undefined)
      .map(([key, value]) => `${encodeURIComponent(key)}=${encodeURIComponent(String(value))}`)
      .join('&')
    return this.call<PagedJobs>('GET', `/api/${platform}/list${suffix ? `?${suffix}` : ''}`)
  }

  /**
   * Ask the backend to navigate a platform to its login page and open the QR
   * panel. Returns immediately: the browser window takes up to 30 s to appear
   * the first time, so the caller polls {@link loginState} instead of waiting.
   */
  triggerLogin(platform: Platform): Promise<LoginTrigger> {
    return this.call<LoginTrigger>('POST', `/api/login/${platform}`)
  }

  /** Whether that platform has finished logging in. */
  loginState(platform: Platform): Promise<LoginState> {
    return this.call<LoginState>('GET', `/api/login/${platform}/status`)
  }

  /** Blacklist entries (Boss store). */
  blacklist(): Promise<Array<Record<string, unknown>>> {
    return this.call<Array<Record<string, unknown>>>('GET', '/api/boss/config/blacklist')
  }

  /** Add one company to the blacklist. */
  addBlacklist(value: string, type: 'company' | 'recruiter' | 'job' = 'company'): Promise<unknown> {
    return this.call('POST', '/api/boss/config/blacklist', { value, type })
  }

  /** Remove one blacklist entry by id. */
  removeBlacklist(id: number): Promise<boolean> {
    return this.call<boolean>('DELETE', `/api/boss/config/blacklist/${id}`)
  }

  /**
   * AI profile (introduce + prompt template).
   *
   * `AiConfigController` wraps the entity in `{success, data, message}` — the
   * old version read `raw` directly and got `undefined` for every field, which
   * is why the settings page and resume page both showed empty introduce/prompt
   * even when the table had real values. Unwrap `data` first; fall back to `raw`
   * for callers that return the entity bare (tests, older endpoints).
   */
  async aiProfile(): Promise<{ id?: number; introduce?: string; prompt?: string }> {
    const raw = await this.call<Record<string, unknown>>('GET', '/api/ai/config')
    const data = (raw['data'] as Record<string, unknown> | undefined) ?? raw
    const list = Array.isArray(data) ? data : [data]
    return (list[0] ?? {}) as { id?: number; introduce?: string; prompt?: string }
  }

  /** Persist the AI profile. */
  saveAiProfile(introduce: string, prompt: string): Promise<unknown> {
    return this.call('POST', '/api/ai/config', { introduce, prompt })
  }

  /**
   * Raw app config (BASE_URL / API_KEY / MODEL / HOOK_URL / …).
   *
   * The backend's `GET /api/config` is the same endpoint the original admin UI
   * used — it returns plaintext values. That's acceptable here: the backend
   * binds to loopback and this panel runs on the same machine, same user.
   */
  async appConfig(): Promise<Record<string, string>> {
    const raw = await this.call<Record<string, unknown>>('GET', '/api/config')
    const data = (raw['data'] as Record<string, unknown>) ?? raw
    const result: Record<string, string> = {}
    for (const [key, value] of Object.entries(data)) {
      result[key] = value == null ? '' : String(value)
    }
    return result
  }

  /** Batch-upsert config keys (missing keys are created automatically). */
  saveAppConfig(patch: Record<string, string>): Promise<unknown> {
    return this.call('POST', '/api/config', patch)
  }

  /** Delete one user-added config key (core keys are rejected server-side). */
  deleteAppConfig(key: string): Promise<unknown> {
    return this.call('DELETE', `/api/config/${encodeURIComponent(key)}`)
  }

  /**
   * Ask the configured LLM to polish a piece of text.
   *
   * Uses `GET /api/ai/chat?content=…` (AiConfigController). The reply comes
   * back wrapped in `{success, data, message}` — `data` is the model's text.
   */
  async aiPolish(text: string): Promise<string> {
    const instruction = '请润色以下求职招呼语，使其更简洁、专业、有吸引力，40字以内，不要出现公司名和岗位名，只输出润色后的文本，不要任何解释：\n\n' + text
    const raw = await this.call<Record<string, unknown>>('GET', `/api/ai/chat?content=${encodeURIComponent(instruction)}`)
    const data = raw['data'] ?? raw
    return typeof data === 'string' ? data : String(data ?? '')
  }

  /**
   * AI usage and budget limits (`GET /api/ai/usage`).
   *
   * `today` is persisted per day in SQLite, `run` is in-memory and resets when a
   * delivery starts. Powers the "AI 用量" card in Settings.
   */
  async aiUsage(): Promise<AiUsage> {
    const raw = await this.call<Record<string, unknown>>('GET', '/api/ai/usage')
    return (raw['data'] as AiUsage | undefined) ?? (raw as unknown as AiUsage)
  }

  /**
   * 今日投递进度与每日目标（`GET /api/delivery/quota`）。
   *
   * 后端每成功投出一份就 +1，所以这个数字和配额闸门用的是同一份数据。
   */
  async deliveryQuota(): Promise<DeliveryQuota> {
    const raw = await this.call<Record<string, unknown>>('GET', '/api/delivery/quota')
    return (raw['data'] as DeliveryQuota | undefined) ?? (raw as unknown as DeliveryQuota)
  }

  /** 清零今天的投递计数（目标配置保留）。 */
  resetDeliveryQuota(): Promise<unknown> {
    return this.call('POST', '/api/delivery/quota/reset')
  }

  /** 手动解除风控冷却（`POST /api/delivery/cooldown/clear`）。 */
  clearCooldown(): Promise<unknown> {
    return this.call('POST', '/api/delivery/cooldown/clear')
  }

  /** 每日汇报设置与预览文本。 */
  async dailyReport(): Promise<DailyReportState> {
    const raw = await this.call<Record<string, unknown>>('GET', '/api/delivery/report')
    return (raw['data'] as DailyReportState | undefined) ?? (raw as unknown as DailyReportState)
  }

  /** 立即推送一次日报。 */
  sendDailyReport(): Promise<unknown> {
    return this.call('POST', '/api/delivery/report/send')
  }

  /** 账号与数据概览（各表行数、当前账号标签）。 */
  async dataSummary(): Promise<DataSummary> {
    const raw = await this.call<Record<string, unknown>>('GET', '/api/data/summary')
    return (raw['data'] as DataSummary | undefined) ?? (raw as unknown as DataSummary)
  }

  /** 导出全部业务数据（不含 API Key 与登录态）。 */
  async exportAllData(): Promise<Record<string, unknown>> {
    const raw = await this.call<Record<string, unknown>>('POST', '/api/data/export')
    return (raw['data'] as Record<string, unknown> | undefined) ?? raw
  }

  /** 分范围清空业务数据；`confirm` 由服务端强制校验。 */
  dataClear(scope: 'jobs' | 'failures' | 'stats' | 'all'): Promise<unknown> {
    return this.call('POST', '/api/data/clear', { scope, confirm: true })
  }

  /** 保存当前招聘账号的标签，仅用于标记。 */
  saveAccountLabel(label: string): Promise<unknown> {
    return this.call('POST', '/api/data/account', { label })
  }

  /** The last imported resume (filename + parse draft), restored on page open. */
  async resumeProfile(): Promise<SavedResumeProfile> {
    let response: Response
    try {
      response = await fetch(`${this.baseUrl}/api/resume/profile`)
    } catch {
      throw new ApiError('无法连接后端', '后端进程可能未启动')
    }
    const text = await response.text()
    if (!response.ok) {
      throw new ApiError(text || `读取已保存简历失败（${response.status}）`)
    }
    return JSON.parse(text) as SavedResumeProfile
  }

  /**
   * Ask the model to score a resume (`POST /api/resume/evaluate`, multipart).
   *
   * Omit `file` to evaluate the resume text saved on the backend — that's how
   * the page works after a reopen, when the browser no longer has the File.
   */
  async evaluateResume(file?: File): Promise<{ evaluation: ResumeEvaluation; meta?: Record<string, unknown> }> {
    const body = new FormData()
    if (file) body.append('file', file)
    else body.append('saved', 'true')
    let response: Response
    try {
      response = await fetch(`${this.baseUrl}/api/resume/evaluate`, { method: 'POST', body })
    } catch {
      throw new ApiError('无法连接后端', '后端进程可能未启动')
    }
    const text = await response.text()
    let parsed: unknown
    try {
      parsed = text ? JSON.parse(text) : undefined
    } catch {
      parsed = text
    }
    if (!response.ok) {
      const record = (parsed ?? {}) as Record<string, unknown>
      const message = typeof record['message'] === 'string' ? record['message'] : ''
      throw new ApiError(message || `评估失败（${response.status}）`)
    }
    return parsed as { evaluation: ResumeEvaluation; meta?: Record<string, unknown> }
  }

  /**
   * Tailor a resume for one job's JD (`POST /api/resume/tailor`, multipart).
   *
   * Omit `file` to use the resume text saved on the backend. Returns structured
   * content only; the user reviews it and then calls
   * {@link JobsApi.exportTailoredResume} for DOCX/PDF.
   */
  async tailorResume(
    file: File | undefined,
    jd: string,
    jobTitle?: string,
    company?: string,
  ): Promise<{ resume: TailoredResume; meta?: Record<string, unknown>; generatedAt?: string }> {
    const body = new FormData()
    if (file) body.append('file', file)
    body.append('jd', jd)
    if (jobTitle?.trim()) body.append('jobTitle', jobTitle.trim())
    if (company?.trim()) body.append('company', company.trim())

    let response: Response
    try {
      response = await fetch(`${this.baseUrl}/api/resume/tailor`, { method: 'POST', body })
    } catch {
      throw new ApiError('无法连接后端', '后端进程可能未启动')
    }
    const text = await response.text()
    let parsed: unknown
    try {
      parsed = text ? JSON.parse(text) : undefined
    } catch {
      parsed = text
    }
    if (!response.ok) {
      const record = (parsed ?? {}) as Record<string, unknown>
      const message = typeof record['message'] === 'string' ? record['message'] : ''
      throw new ApiError(message || `定制失败（${response.status}）`)
    }
    return parsed as { resume: TailoredResume; meta?: Record<string, unknown>; generatedAt?: string }
  }

  /** Download a tailored resume as DOCX or PDF (`POST /api/resume/tailor/{format}`). */
  async exportTailoredResume(
    resume: TailoredResume,
    format: 'docx' | 'pdf',
    jobTitle?: string,
    company?: string,
  ): Promise<Blob> {
    let response: Response
    try {
      response = await fetch(`${this.baseUrl}/api/resume/tailor/${format}`, {
        method: 'POST',
        headers: { 'content-type': 'application/json' },
        body: JSON.stringify({ resume, jobTitle: jobTitle ?? '', company: company ?? '' }),
      })
    } catch {
      throw new ApiError('无法连接后端', '后端进程可能未启动')
    }
    if (!response.ok) {
      const message = await response.text()
      throw new ApiError(message || `导出失败（${response.status}）`)
    }
    return await response.blob()
  }

  /** Current state of the Boss chat -> auto tailor watcher. */
  async autoTailorState(): Promise<AutoTailorState> {
    let response: Response
    try {
      response = await fetch(`${this.baseUrl}/api/resume/auto`)
    } catch {
      throw new ApiError('无法连接后端', '后端进程可能未启动')
    }
    const text = await response.text()
    if (!response.ok) {
      throw new ApiError(text || `读取自动生成状态失败（${response.status}）`)
    }
    return JSON.parse(text) as AutoTailorState
  }

  /**
   * Enable/disable auto tailoring. Enabling with a file also saves that resume's
   * extracted text locally for unattended generation.
   */
  async setAutoTailor(enabled: boolean, file?: File): Promise<AutoTailorState> {
    const body = new FormData()
    body.append('enabled', enabled ? 'true' : 'false')
    if (file) body.append('file', file)
    let response: Response
    try {
      response = await fetch(`${this.baseUrl}/api/resume/auto`, { method: 'POST', body })
    } catch {
      throw new ApiError('无法连接后端', '后端进程可能未启动')
    }
    const text = await response.text()
    let parsed: unknown
    try {
      parsed = text ? JSON.parse(text) : undefined
    } catch {
      parsed = text
    }
    if (!response.ok) {
      const record = (parsed ?? {}) as Record<string, unknown>
      const message = typeof record['message'] === 'string' ? record['message'] : ''
      throw new ApiError(message || `保存自动生成设置失败（${response.status}）`)
    }
    return parsed as AutoTailorState
  }

  /** Clear the saved resume text and disable auto tailoring. */
  async clearAutoTailorProfile(): Promise<AutoTailorState> {
    let response: Response
    try {
      response = await fetch(`${this.baseUrl}/api/resume/auto/profile`, { method: 'DELETE' })
    } catch {
      throw new ApiError('无法连接后端', '后端进程可能未启动')
    }
    const text = await response.text()
    if (!response.ok) {
      throw new ApiError(text || `清除失败（${response.status}）`)
    }
    return JSON.parse(text) as AutoTailorState
  }

  /** Trigger one Boss chat scan now; the backend runs it asynchronously. */
  async scanAutoTailor(): Promise<{ started: boolean; message?: string; state?: AutoTailorState }> {
    let response: Response
    try {
      response = await fetch(`${this.baseUrl}/api/resume/auto/scan`, { method: 'POST' })
    } catch {
      throw new ApiError('无法连接后端', '后端进程可能未启动')
    }
    const text = await response.text()
    const parsed = text ? JSON.parse(text) : {}
    if (!response.ok) {
      throw new ApiError(parsed.message || `扫描失败（${response.status}）`)
    }
    return parsed as { started: boolean; message?: string; state?: AutoTailorState }
  }

  /** Retry one failed auto-generated result. */
  async retryAutoTailor(id: number): Promise<{ success: boolean; message?: string; state?: AutoTailorState }> {
    let response: Response
    try {
      response = await fetch(`${this.baseUrl}/api/resume/auto/${id}/retry`, { method: 'POST' })
    } catch {
      throw new ApiError('无法连接后端', '后端进程可能未启动')
    }
    const text = await response.text()
    const parsed = text ? JSON.parse(text) : {}
    if (!response.ok) {
      throw new ApiError(parsed.message || `重试失败（${response.status}）`)
    }
    return parsed as { success: boolean; message?: string; state?: AutoTailorState }
  }

  /** Download one auto-generated DOCX/PDF. */
  async downloadAutoTailor(id: number, format: 'docx' | 'pdf'): Promise<Blob> {
    let response: Response
    try {
      response = await fetch(`${this.baseUrl}/api/resume/auto/${id}/${format}`)
    } catch {
      throw new ApiError('无法连接后端', '后端进程可能未启动')
    }
    if (!response.ok) {
      const message = await response.text()
      throw new ApiError(message || `下载失败（${response.status}）`)
    }
    return await response.blob()
  }

  /**
   * Render a resume into a long image and save it as the Boss resume image
   * (`POST /api/resume/image`, multipart).
   *
   * One call does both: the backend lays the extracted text out with Java2D and
   * writes the result into the same storage the manual upload uses, so an
   * enabled `发送图片简历` will send this image without a second upload.
   * Omit `file` to render the resume text saved on the backend.
   */
  async generateResumeImage(file?: File): Promise<ResumeImageResult> {
    const body = new FormData()
    if (file) body.append('file', file)
    else body.append('saved', 'true')
    let response: Response
    try {
      response = await fetch(`${this.baseUrl}/api/resume/image`, { method: 'POST', body })
    } catch {
      throw new ApiError('无法连接后端', '后端进程可能未启动')
    }
    const text = await response.text()
    let parsed: unknown
    try {
      parsed = text ? JSON.parse(text) : undefined
    } catch {
      parsed = text
    }
    if (!response.ok) {
      const record = (parsed ?? {}) as Record<string, unknown>
      const message = typeof record['message'] === 'string' ? record['message'] : ''
      throw new ApiError(message || `生成长图失败（${response.status}）`)
    }
    return parsed as ResumeImageResult
  }

  /** Upload or replace the Boss resume image (multipart, field name `file`). */
  async uploadResumeImage(file: File): Promise<ResumeImageMeta> {
    const body = new FormData()
    body.append('file', file)
    let response: Response
    try {
      response = await fetch(`${this.baseUrl}/api/boss/config/resume-image`, { method: 'POST', body })
    } catch {
      throw new ApiError('无法连接后端', '后端进程可能未启动')
    }
    const payload = await response.json() as { success?: boolean; message?: string; resumeImage?: ResumeImageMeta }
    if (!response.ok || !payload.success) {
      throw new ApiError(payload.message ?? `上传失败（${response.status}）`)
    }
    return payload.resumeImage ?? { exists: false }
  }

  /** URL for the resume image binary (use as `<img src>`); 404 when none uploaded. */
  resumeImageContentUrl(): string {
    return `${this.baseUrl}/api/boss/config/resume-image/content`
  }

  /** Download URL for the job export. */
  exportUrl(query: Record<string, string | number> = {}): string {
    const suffix = Object.entries(query)
      .filter(([, value]) => value !== '' && value !== undefined)
      .map(([key, value]) => `${encodeURIComponent(key)}=${encodeURIComponent(String(value))}`)
      .join('&')
    return `${this.baseUrl}/api/export/jobs${suffix ? `?${suffix}` : ''}`
  }
}

/** Pixel-accurate "n minutes ago" used by the run log. */
export function timeLabel(value: unknown): string {
  if (typeof value !== 'string' || value.length === 0) return ''
  const date = new Date(value)
  if (Number.isNaN(date.getTime())) return value
  const diff = Date.now() - date.getTime()
  if (diff < 60_000) return '刚刚'
  if (diff < 3_600_000) return `${Math.floor(diff / 60_000)} 分钟前`
  if (diff < 86_400_000) return `${Math.floor(diff / 3_600_000)} 小时前`
  return date.toLocaleDateString('zh-CN')
}
