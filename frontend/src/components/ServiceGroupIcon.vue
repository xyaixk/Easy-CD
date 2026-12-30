<script setup>
import { computed } from 'vue'

const props = defineProps({ text: { type: String, required: true } })
const chars = computed(() => Array.from(props.text))
const abbreviation = computed(() => /^[A-Za-z0-9]{3,4}$/.test(props.text))
const lines = computed(() => {
  if (chars.value.length <= 2 || abbreviation.value) return [props.text]
  return [chars.value.slice(0, 2).join(''), chars.value.slice(2).join('')]
})
</script>

<template>
  <span class="group-icon" :data-length="chars.length" :class="{ abbreviation }">
    <span v-for="(line, index) in lines" :key="index">{{ line }}</span>
  </span>
</template>

<style scoped>
.group-icon {
  display: grid;
  place-content: center;
  width: 36px;
  height: 36px;
  text-align: center;
  white-space: nowrap;
  font-size: 12px;
  font-weight: 600;
  line-height: 1.2;
}

.group-icon[data-length="1"] { font-size: 16px; }
.group-icon[data-length="2"] { font-size: 14px; }
.abbreviation { font-family: Consolas, monospace; }
</style>
