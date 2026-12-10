<template>
  <main class="settings-shell preferences-page">
    <h1>设置</h1>
    <p v-if="loading" class="hint" role="status">读取配置中…</p>
    <div v-if="loadError" class="settings-warning" role="alert">{{ loadError }} <button class="text" @click="loadSettings">重新读取</button></div>
    <div class="panel">
      <div class="panel-head"><h3>模型与联网服务</h3><span class="settings-restart">保存后重启后端生效</span></div>
      <fieldset class="panel-body settings-form" :disabled="loading || !!loadError || saving">
        <label>模型 API 地址<input v-model.trim="form.llm_base_url" type="url" placeholder="https://api.deepseek.com" /></label>
        <label>模型名称<input v-model.trim="form.llm_model" type="text" placeholder="deepseek-chat" /></label>
        <label>模型 API Key<input v-model="form.llm_api_key" type="password" autocomplete="new-password" :placeholder="settings.llm_api_key_configured ? `已配置${settings.llm_api_key_masked ? ' ' + settings.llm_api_key_masked : ''}，留空保持不变` : '输入模型服务 Key'" /></label>
        <label v-if="settings.llm_api_key_configured" class="checkbox-row"><input v-model="form.clear_llm_api_key" type="checkbox" /> 清除已保存的模型 Key</label>
        <label>Tavily 联网搜索 API Key<input v-model="form.tavily_api_key" type="password" autocomplete="new-password" :placeholder="settings.tavily_api_key_configured ? `已配置${settings.tavily_api_key_masked ? ' ' + settings.tavily_api_key_masked : ''}，留空保持不变` : '输入 Tavily Key（可选）'" /></label>
        <label v-if="settings.tavily_api_key_configured" class="checkbox-row"><input v-model="form.clear_tavily_api_key" type="checkbox" /> 清除已保存的联网搜索 Key</label>
        <label>解析 / Embedding 服务地址<input v-model.trim="form.sidecar_base_url" type="url" placeholder="http://localhost:8100" /></label>
        <div class="settings-actions"><button class="primary" :disabled="saving" @click="saveSettings">{{ saving ? '保存中…' : '保存配置' }}</button><span v-if="saveMessage" class="settings-message" role="status" :class="{ error: saveError }">{{ saveMessage }}</span></div>
        <p class="hint">Docker 部署保存后执行 <code>docker compose restart backend</code>。</p>
      </fieldset>
    </div>

    <div class="panel">
      <div class="panel-head"><h3>任务通知</h3></div>
      <div class="panel-body">
        <label class="notification-setting"><input v-model="systemNotifications" type="checkbox" @change="saveNotificationPreference" /> 研究任务完成或需要确认时使用系统通知</label>
        <p class="hint" style="margin-top: 8px">浏览器会在首次启用时请求通知权限；关闭后仍保留页面内通知。</p>
      </div>
    </div>

    <details class="service-details"><summary>服务状态与研究参数</summary>
      <p v-if="healthError" role="status">{{ healthError }} <button class="text" @click="loadHealth">重试</button></p>
      <div class="kv" v-for="service in services" :key="service.name"><b>{{ service.name }}</b>
        <span class="status" :class="service.ok ? 'ok' : service.state === 'unknown' ? 'warn' : 'bad'">{{ service.state === 'unknown' ? '未探测' : service.ok ? '正常' : '不可用' }}</span>
      </div>
      <div class="kv"><b>研究时间预算</b>{{ budget.timeout === '—' ? '未读取' : Math.round(Number(budget.timeout) / 60) + ' 分钟' }}</div>
      <div class="kv"><b>研究循环上限</b>{{ budget.loops }}</div>
      <div class="kv"><b>无进展停止阈值</b>{{ budget.noProgress }}</div>
    </details>
  </main>
</template>

<script setup>
import { onMounted, ref } from 'vue'
import { api } from '../api.js'

const services = ref([])
const loading = ref(true)
const loadError = ref('')
const healthError = ref('')
const budget = ref({ timeout: '—', loops: '—', noProgress: '—' })
const systemNotifications = ref(localStorage.getItem('researchpilot-system-notifications') === 'true')
const settings = ref({ llm_api_key_configured: false, tavily_api_key_configured: false, llm_api_key_masked: '', tavily_api_key_masked: '' })
const form = ref({ llm_base_url: '', llm_model: '', llm_api_key: '', clear_llm_api_key: false, tavily_api_key: '', clear_tavily_api_key: false, sidecar_base_url: '' })
const saving = ref(false)
const saveMessage = ref('')
const saveError = ref(false)

function copySettings(value) {
  settings.value = value
  form.value.llm_base_url = value.llm_base_url || ''
  form.value.llm_model = value.llm_model || ''
  form.value.sidecar_base_url = value.sidecar_base_url || ''
  form.value.llm_api_key = ''
  form.value.tavily_api_key = ''
  form.value.clear_llm_api_key = false
  form.value.clear_tavily_api_key = false
}

async function saveSettings() {
  saving.value = true
  saveMessage.value = ''
  saveError.value = false
  try {
    const result = await api.updateSettings(form.value)
    copySettings(result)
    saveMessage.value = '已保存。重启后端后生效。'
  } catch (error) {
    saveError.value = true
    saveMessage.value = error.message || '保存失败，请检查配置。'
  } finally {
    saving.value = false
  }
}

async function saveNotificationPreference() {
  if (systemNotifications.value && 'Notification' in window && Notification.permission === 'default') {
    const permission = await Notification.requestPermission()
    if (permission !== 'granted') systemNotifications.value = false
  }
  localStorage.setItem('researchpilot-system-notifications', String(systemNotifications.value))
}

async function loadSettings() {
  loading.value = true
  loadError.value = ''
  try { copySettings(await api.settings()) }
  catch { loadError.value = '配置读取失败，请重试。' }
  finally { loading.value = false }
}

async function loadHealth() {
  healthError.value = ''
  try {
    const health = await api.health()
    budget.value = {
      timeout: health.budget_timeout_seconds || '—',
      loops: health.budget_max_loop_visits || '—',
      noProgress: health.budget_no_progress_rounds || '—'
    }
    services.value = [
      { name: '研究服务', ok: true, state: 'ok' },
      { name: 'PostgreSQL', ok: health.database === 'ok', state: health.database },
      { name: '检索服务', ok: health.retrieval === 'ok', state: health.retrieval },
      { name: 'Sidecar 解析/Embedding', ok: health.sidecar === 'ok', state: health.sidecar }
    ]
  } catch { healthError.value = '暂时无法获取服务状态。' }
}

onMounted(() => { loadSettings(); loadHealth() })
</script>
