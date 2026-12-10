<template>
  <header class="topbar">
    <button class="sr-brand" @click="$emit('navigate', 'home')"><BookOpen :size="17" />ResearchPilot</button>
    <span class="preview-label">设计预览</span><span class="spacer"></span>
    <router-link to="/" class="settings">进入工作台 <ArrowUpRight :size="14" /></router-link>
  </header>
  <main class="sr-main"><slot /></main>
</template>
<script setup>
import { ArrowUpRight, BookOpen } from '@lucide/vue'
defineEmits(['navigate'])
</script>
