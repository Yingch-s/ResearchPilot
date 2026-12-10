<template>
  <section class="sr-entry-card preview-entry">
    <h2>{{ chat.question }}</h2>
    <label class="mode-option"><input type="checkbox" :checked="mode === 'deep'" @change="$emit('update:mode', $event.target.checked ? 'deep' : 'quick')" />深度研究</label>
    <div v-if="mode === 'deep'" class="preview-result"><h3>研究计划示例</h3><ol><li>提取方法与训练条件</li><li>比较数据集及评价指标</li><li>汇总差异并生成报告</li></ol></div>
    <div v-else class="preview-result"><h3>回答示例</h3><p>{{ chat.answer }}</p><details><summary>引用来源</summary>Dense Passage Retrieval for Open-Domain Question Answering</details></div>
  </section>
</template>
<script setup>
defineProps({ mode: String, chat: Object })
defineEmits(['update:mode'])
</script>
