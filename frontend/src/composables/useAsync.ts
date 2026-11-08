import { onMounted, ref, shallowRef } from 'vue'
import { ApiError } from '@/api/request'

/**
 * 页面级异步状态：data / loading / error + run/refresh。
 * 默认在 onMounted 时自动执行一次。
 */
export function useAsync<T>(loader: () => Promise<T>, immediate = true) {
  const data = shallowRef<T | null>(null)
  const loading = ref(false)
  const error = ref<ApiError | null>(null)

  async function run(): Promise<T | null> {
    loading.value = true
    error.value = null
    try {
      data.value = await loader()
      return data.value
    } catch (e) {
      error.value =
        e instanceof ApiError ? e : new ApiError(500, '加载失败，请稍后重试')
      return null
    } finally {
      loading.value = false
    }
  }

  if (immediate) {
    onMounted(run)
  }

  return { data, loading, error, run, refresh: run }
}
