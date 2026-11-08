<script setup lang="ts">
import { computed, ref } from 'vue'
import { Search } from '@element-plus/icons-vue'
import { listMovies } from '@/api/movies'
import { useAsync } from '@/composables/useAsync'
import MovieCard from '@/components/movie/MovieCard.vue'
import EmptyState from '@/components/common/EmptyState.vue'
import PageError from '@/components/common/PageError.vue'
import PageLoading from '@/components/common/PageLoading.vue'

const keyword = ref('')

const { data, loading, error, refresh } = useAsync(listMovies)

const movies = computed(() => data.value ?? [])

const filtered = computed(() => {
  const key = keyword.value.trim().toLowerCase()
  if (!key) return movies.value
  return movies.value.filter((movie) =>
    [movie.title, movie.director, movie.actors].some((field) =>
      field?.toLowerCase().includes(key),
    ),
  )
})
</script>

<template>
  <div class="tc-container">
    <section class="hero">
      <div>
        <h1>正在热映</h1>
        <p>选一部电影，挑一个好座位。</p>
      </div>
      <el-input
        v-model="keyword"
        class="search"
        placeholder="搜索片名、导演或演员"
        :prefix-icon="Search"
        clearable
      />
    </section>

    <PageLoading v-if="loading" variant="list" />

    <PageError v-else-if="error" :message="error.message" @retry="refresh" />

    <template v-else>
      <div v-if="filtered.length" class="movie-grid">
        <MovieCard
          v-for="movie in filtered"
          :key="movie.id"
          :movie="movie"
        />
      </div>

      <EmptyState
        v-else-if="keyword"
        description="没有找到匹配的影片"
        action-text="清空搜索"
        @action="keyword = ''"
      />

      <EmptyState v-else description="暂无上映影片" />
    </template>
  </div>
</template>

<style scoped>
.hero {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  gap: 24px;
  margin-bottom: 28px;
}

.hero h1 {
  font-size: clamp(24px, 3vw, 34px);
  letter-spacing: -0.02em;
}

.hero p {
  color: var(--tc-ink-3);
  margin-top: 4px;
}

.search {
  max-width: 320px;
}

.movie-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(190px, 1fr));
  gap: 20px;
}

@media (max-width: 640px) {
  .hero {
    flex-direction: column;
    align-items: stretch;
    gap: 12px;
  }

  .search {
    max-width: none;
  }

  .movie-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
    gap: 14px;
  }
}
</style>
