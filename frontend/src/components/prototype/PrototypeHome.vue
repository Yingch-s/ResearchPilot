<template>
  <section class="home-shell library-page">
    <header class="library-head"><h1>研究专题</h1></header>
    <div class="library-toolbar"><strong>示例专题</strong><label class="library-search"><Search :size="15" /><input v-model="query" type="search" aria-label="搜索示例专题" placeholder="搜索专题" /></label></div>
    <ul class="library-list">
      <li v-for="topic in visible" :key="topic.name" class="library-row">
        <router-link :to="{ path: '/prototype/quick', query: { topic: topic.name } }" class="notebook-link">
          <span class="book-cover"><BookOpen :size="20" /></span><span class="book-title"><strong>{{ topic.name }}</strong><small>{{ topic.description }}</small></span><span class="book-count">{{ topic.papers }} 篇资料</span>
        </router-link>
      </li>
    </ul>
    <p v-if="!visible.length" class="empty">没有匹配的专题</p>
  </section>
</template>
<script setup>
import { computed, ref } from 'vue'
import { BookOpen, Search } from '@lucide/vue'
const query = ref('')
const topics = [
  { symbol: 'D', name: 'Dense Retrieval', description: '跨文献对比密集检索方法', papers: 12, activity: '昨天有新对话' },
  { symbol: 'G', name: '图神经网络研究', description: '模型结构、训练数据与实验设置', papers: 8, activity: '2 个待审阅结果' },
  { symbol: 'M', name: 'Materials Research', description: '材料发现与实验方法综述', papers: 5, activity: '上周更新' }
]
const visible = computed(() => topics.filter(t => t.name.toLowerCase().includes(query.value.trim().toLowerCase())))
</script>
