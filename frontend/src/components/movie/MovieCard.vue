<script setup lang="ts">
import type { Movie } from '@/types/api'
import { formatDuration, releaseYear } from '@/utils/format'
import MoviePoster from './MoviePoster.vue'

defineProps<{ movie: Movie }>()
</script>

<template>
  <router-link :to="`/movies/${movie.id}`" class="movie-card">
    <MoviePoster :id="movie.id" :title="movie.title" :rating="movie.rating" />

    <div class="card-body">
      <h3 class="title">{{ movie.title }}</h3>
      <p class="meta">
        {{ releaseYear(movie.releaseDate) || '—' }} ·
        {{ formatDuration(movie.durationMin) }}
      </p>
      <p class="meta ellipsis">导演：{{ movie.director }}</p>
    </div>
  </router-link>
</template>

<style scoped>
.movie-card {
  display: block;
  background: var(--tc-surface);
  border: 1px solid var(--tc-line);
  border-radius: var(--tc-radius);
  overflow: hidden;
  box-shadow: var(--tc-shadow-sm);
  transition:
    transform 0.2s ease,
    box-shadow 0.2s ease;
}

.movie-card:hover {
  transform: translateY(-3px);
  box-shadow: var(--tc-shadow);
}

.card-body {
  padding: 14px 14px 16px;
}

.title {
  font-size: 16px;
  font-weight: 700;
  margin-bottom: 4px;
}

.meta {
  font-size: 13px;
  color: var(--tc-ink-3);
}

.ellipsis {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
</style>
