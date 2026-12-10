<template>
  <div class="sr-workspace preview-workspace">
    <PrototypeSources />
    <section class="sr-panel sr-research">
      <header class="sr-research-head"><h1>{{ $route.query.topic || 'Dense Retrieval' }}</h1></header>
      <PrototypeEntryCard :chat="chats[active]" :mode="initialMode" @update:mode="value => $router.push({ path: '/prototype/' + value, query: $route.query })" />
    </section>
    <PrototypeHistory v-model="active" :chats="chats" />
  </div>
</template>
<script setup>
import { ref } from 'vue'
import PrototypeSources from './PrototypeSources.vue'
import PrototypeHistory from './PrototypeHistory.vue'
import PrototypeEntryCard from './PrototypeEntryCard.vue'
const active = ref(0)
const chats = [
  { title: '论文核心方法比较', question: 'DPR 如何检索相关段落？', answer: 'DPR 分别编码问题与段落，通过向量内积检索相关段落。', time: '今天 14:20' },
  { title: '训练数据与评价指标', question: '如何衡量检索效果？', answer: '论文统计排名前 k 的段落中至少有一段包含正确答案的问题比例。', time: '昨天 18:05' },
  { title: '先从 DPR 论文开始', question: '这篇论文研究什么问题？', answer: '作者研究开放域问答中的第一步：怎样从大量文本中找到能回答问题的段落。', time: '9 月 30 日' }
]
defineProps({ initialMode: { type: String, default: 'quick' } })
</script>
