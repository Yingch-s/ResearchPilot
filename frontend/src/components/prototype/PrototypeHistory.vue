<template>
  <aside class="sr-panel sr-history" :class="{ collapsed }"><div class="sr-panel-head"><div><h2>对话历史</h2></div><button class="sr-plain-button" @click="collapsed = !collapsed">{{ collapsed ? '←' : '→' }}</button></div><template v-if="!collapsed"><div class="sr-history-list"><button v-for="(chat, i) in chats" :key="chat.title" class="sr-history-item" :class="{ active: i === modelValue }"  :aria-pressed="i === modelValue" @click="$emit('update:modelValue', i)"><span class="sr-chat-dot"></span><span><strong>{{ chat.title }}</strong><small>{{ chat.time }}</small></span></button></div></template></aside>
</template>
<script setup>
import { ref } from 'vue'
defineProps({ modelValue: Number, chats: Array })
defineEmits(['update:modelValue'])
const collapsed = ref(false)
</script>
