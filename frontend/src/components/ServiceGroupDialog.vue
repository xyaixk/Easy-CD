<script setup>
import { computed, nextTick, ref, watch } from 'vue'
import ServiceGroupIcon from './ServiceGroupIcon.vue'
import { useBodyScrollLock } from '@/composables/useBodyScrollLock'
import { groupNavIcon, isValidNavIcon } from '@/utils/groupNavigation'

const props = defineProps({
  visible: {
    type: Boolean,
    default: false
  },
  mode: {
    type: String,
    default: 'create'
  },
  group: {
    type: Object,
    default: null
  },
  loading: {
    type: Boolean,
    default: false
  }
})

useBodyScrollLock(() => props.visible)

const emit = defineEmits(['close', 'confirm'])
const name = ref('')
const navIcon = ref('')
const iconValid = computed(() => isValidNavIcon(navIcon.value))
const preview = computed(() => iconValid.value ? groupNavIcon(name.value, navIcon.value) : '?')
const nameInput = ref(null)

watch(
  () => [props.visible, props.group],
  async ([visible]) => {
    if (!visible) return
    name.value = props.group?.name || ''
    navIcon.value = props.group?.navIcon || ''
    await nextTick()
    nameInput.value?.focus()
    nameInput.value?.select()
  },
  { immediate: true }
)

const close = () => {
  if (!props.loading) emit('close')
}

const submit = () => {
  const normalizedName = name.value.trim()
  if (!normalizedName || !iconValid.value || props.loading) return
  emit('confirm', { name: normalizedName, navIcon: navIcon.value.trim() })
}
</script>

<template>
  <Teleport to="body">
    <div v-if="visible" class="group-dialog-mask">
      <form class="group-dialog" @submit.prevent="submit">
        <header class="group-dialog-header">
          <h3>{{ mode === 'edit' ? '编辑分组' : '新建分组' }}</h3>
          <button type="button" class="icon-button" aria-label="关闭" @click="close">×</button>
        </header>

        <div class="group-dialog-body">
          <label for="service-group-name">分组名称</label>
          <div class="name-field">
            <input
              id="service-group-name"
              ref="nameInput"
              v-model="name"
              maxlength="50"
              autocomplete="off"
              placeholder="请输入分组名称"
            >
            <span class="character-count">{{ name.length }}/50</span>
          </div>
          <label for="group-nav-icon">导航图标 <span class="optional">选填</span></label>
          <div class="icon-field">
            <input
              id="group-nav-icon"
              v-model="navIcon"
              autocomplete="off"
              placeholder="留空使用分组名称首字"
              aria-describedby="nav-icon-hint"
              :aria-invalid="!iconValid"
            >
            <span>预览</span>
            <ServiceGroupIcon class="icon-preview" :text="preview" />
          </div>
          <p id="nav-icon-hint" :class="{ invalid: !iconValid }" aria-live="polite">
            {{ iconValid ? '最多 4 个字，支持汉字、英文字母和数字。' : '请留空或输入 1～4 个汉字、英文字母或数字。' }}
          </p>
        </div>

        <footer class="group-dialog-footer">
          <button type="button" class="button secondary" :disabled="loading" @click="close">取消</button>
          <button type="submit" class="button primary" :disabled="!name.trim() || !iconValid || loading">
            {{ loading ? '保存中…' : '保存' }}
          </button>
        </footer>
      </form>
    </div>
  </Teleport>
</template>

<style scoped>
.group-dialog-mask {
  position: fixed;
  inset: 0;
  z-index: 1200;
  display: grid;
  place-items: center;
  padding: 1rem;
  background: rgba(15, 23, 42, 0.52);
  backdrop-filter: blur(3px);
}

.group-dialog {
  width: min(420px, 100%);
  overflow: hidden;
  background: var(--bg-secondary);
  border: 1px solid var(--border-color);
  border-radius: 14px;
  box-shadow: var(--shadow-xl);
}

.group-dialog-header,
.group-dialog-footer {
  display: flex;
  align-items: center;
  padding: 1.25rem 1.5rem;
}

.group-dialog-header {
  justify-content: space-between;
  border-bottom: 1px solid var(--border-color);
}

.group-dialog-header h3 {
  margin: 0;
  color: var(--text-primary);
  font-size: 1.1rem;
}

.icon-button {
  width: 2rem;
  height: 2rem;
  padding: 0;
  color: var(--text-secondary);
  font-size: 1.5rem;
  line-height: 1;
  background: transparent;
  border: 0;
  border-radius: 6px;
  cursor: pointer;
}

.icon-button:hover {
  color: var(--text-primary);
  background: var(--bg-hover);
}

.group-dialog-body {
  display: grid;
  gap: 0.55rem;
  padding: 1.5rem;
}

.group-dialog-body label {
  color: var(--text-primary);
  font-size: 0.9rem;
  font-weight: 600;
}

.group-dialog-body input {
  width: 100%;
  padding: 0.75rem 3.5rem 0.75rem 0.9rem;
  color: var(--text-primary);
  background: var(--bg-primary);
  border: 1px solid var(--border-color);
  border-radius: 9px;
  outline: none;
}

.group-dialog-body input:focus {
  border-color: var(--primary-color);
  box-shadow: 0 0 0 3px var(--primary-light);
}

.name-field {
  position: relative;
  margin-bottom: 0.5rem;
}

.character-count {
  position: absolute;
  right: 0.9rem;
  top: 50%;
  transform: translateY(-50%);
  color: var(--text-tertiary);
  font-size: 0.75rem;
  pointer-events: none;
}

.optional, .icon-field, #nav-icon-hint {
  color: var(--text-secondary);
  font-size: 0.8rem;
  font-weight: 400;
}

.icon-field {
  display: grid;
  grid-template-columns: minmax(0, 1fr) auto 36px;
  align-items: center;
  gap: 0.75rem;
}

.icon-field input {
  padding-right: 0.5rem;
}

.icon-preview {
  background: var(--primary-color);
  color: white;
  border-radius: 8px;
}

#nav-icon-hint.invalid {
  color: var(--danger-color);
}

.group-dialog-footer {
  justify-content: flex-end;
  gap: 0.75rem;
  border-top: 1px solid var(--border-color);
}

.button {
  min-width: 5rem;
  padding: 0.65rem 1rem;
  border: 1px solid transparent;
  border-radius: 8px;
  cursor: pointer;
}

.button:disabled {
  opacity: 0.55;
  cursor: not-allowed;
}

.button.secondary {
  color: var(--text-primary);
  background: var(--bg-primary);
  border-color: var(--border-color);
}

.button.primary {
  color: white;
  background: var(--primary-color);
}
</style>
