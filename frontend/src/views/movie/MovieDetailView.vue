<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import dayjs from 'dayjs'
import type { Movie, ScheduleDetail } from '@/types/api'
import { getMovie } from '@/api/movies'
import { getSchedule, listSchedules } from '@/api/schedules'
import { ApiError } from '@/api/request'
import { formatDuration, releaseYear, weekdayLabel } from '@/utils/format'
import MoviePoster from '@/components/movie/MoviePoster.vue'
import ScheduleDateGroup from '@/components/schedule/ScheduleDateGroup.vue'
import EmptyState from '@/components/common/EmptyState.vue'
import PageError from '@/components/common/PageError.vue'
import PageLoading from '@/components/common/PageLoading.vue'

const route = useRoute()
const router = useRouter()

const movieId = computed(() => Number(route.params.id))
const movie = ref<Movie | null>(null)
const schedules = ref<ScheduleDetail[]>([])
const loading = ref(true)
const error = ref<ApiError | null>(null)

async function load(): Promise<void> {
  loading.value = true
  error.value = null

  try {
    const [detail, list] = await Promise.all([
      getMovie(movieId.value),
      listSchedules(movieId.value),
    ])

    movie.value = detail

    // 列表接口没有影院名，逐场补详情；失败时降级，不阻塞整页
    const enriched = await Promise.allSettled(
      list.map((schedule) => getSchedule(schedule.id, true)),
    )

    schedules.value = list.map((schedule, index) => {
      const result = enriched[index]
      if (result?.status === 'fulfilled') return result.value

      return {
        scheduleId: schedule.id,
        hallName: schedule.hallName,
        startTime: schedule.startTime,
        endTime: schedule.endTime,
        price: schedule.price,
        movieId: schedule.movieId,
        movieTitle: detail.title,
        durationMin: detail.durationMin,
        cinemaId: schedule.cinemaId,
        cinemaName: '',
        cinemaAddress: '',
      }
    })
  } catch (e) {
    error.value =
      e instanceof ApiError ? e : new ApiError(500, '加载失败，请稍后重试')
  } finally {
    loading.value = false
  }
}

const groups = computed(() => {
  const map = new Map<string, ScheduleDetail[]>()

  for (const schedule of schedules.value) {
    const key = dayjs(schedule.startTime).format('YYYY-MM-DD')
    const items = map.get(key) ?? []
    items.push(schedule)
    map.set(key, items)
  }

  return [...map.entries()]
    .sort(([a], [b]) => a.localeCompare(b))
    .map(([key, items]) => ({
      key,
      dateLabel: dayjs(key).format('M月D日'),
      weekday: weekdayLabel(key),
      items: [...items].sort((a, b) => a.startTime.localeCompare(b.startTime)),
    }))
})

function selectSchedule(scheduleId: number): void {
  void router.push(`/schedules/${scheduleId}/seats`)
}

onMounted(load)
</script>

<template>
  <div class="tc-container">
    <PageLoading v-if="loading" variant="detail" :rows="8" />

    <template v-else-if="error">
      <PageError
        v-if="error.code !== 404"
        :message="error.message"
        @retry="load"
      />
      <EmptyState
        v-else
        description="影片不存在或已下映"
        action-text="返回影片列表"
        @action="router.push('/')"
      />
    </template>

    <template v-else-if="movie">
      <section class="movie-hero">
        <div class="poster-wrap">
          <MoviePoster
            :id="movie.id"
            :title="movie.title"
            :rating="movie.rating"
            variant="hero"
          />
        </div>

        <div class="movie-info">
          <router-link to="/" class="back">← 返回列表</router-link>
          <h1>{{ movie.title }}</h1>

          <div class="score-row">
            <span class="score">{{ Number(movie.rating).toFixed(1) }}</span>
            <span class="score-label">评分</span>
          </div>

          <dl class="meta-list">
            <div>
              <dt>导演</dt>
              <dd>{{ movie.director }}</dd>
            </div>
            <div>
              <dt>主演</dt>
              <dd>{{ movie.actors }}</dd>
            </div>
            <div>
              <dt>时长</dt>
              <dd>{{ formatDuration(movie.durationMin) }}</dd>
            </div>
            <div>
              <dt>上映</dt>
              <dd>{{ releaseYear(movie.releaseDate) }}</dd>
            </div>
          </dl>
        </div>
      </section>

      <section class="schedule-section">
        <h2 class="tc-section-title">选择场次</h2>
        <p class="tc-section-subtitle">点击场次进入选座</p>

        <template v-if="groups.length">
          <ScheduleDateGroup
            v-for="group in groups"
            :key="group.key"
            :date-label="group.dateLabel"
            :weekday="group.weekday"
            :items="group.items"
            @select="selectSchedule"
          />
        </template>

        <EmptyState v-else description="该影片暂未排片" />
      </section>
    </template>
  </div>
</template>

<style scoped>
.movie-hero {
  display: grid;
  grid-template-columns: 260px 1fr;
  gap: 40px;
  align-items: start;
  padding-bottom: 32px;
  border-bottom: 1px solid var(--tc-line);
}

.poster-wrap {
  max-width: 260px;
}

.back {
  display: inline-block;
  color: var(--tc-ink-3);
  font-size: 13px;
  margin-bottom: 12px;
}

.movie-info h1 {
  font-size: clamp(26px, 4vw, 40px);
  letter-spacing: -0.02em;
  line-height: 1.2;
}

.score-row {
  display: flex;
  align-items: baseline;
  gap: 8px;
  margin: 14px 0 22px;
}

.score {
  font-size: 30px;
  font-weight: 800;
  color: var(--tc-brand-dark);
}

.score-label {
  color: var(--tc-ink-3);
  font-size: 13px;
}

.meta-list {
  display: grid;
  gap: 10px;
  margin: 0;
}

.meta-list > div {
  display: flex;
  gap: 16px;
}

.meta-list dt {
  flex: 0 0 48px;
  color: var(--tc-ink-3);
  font-size: 13px;
}

.meta-list dd {
  margin: 0;
  color: var(--tc-ink-2);
}

.schedule-section {
  padding-top: 32px;
}

@media (max-width: 900px) {
  .movie-hero {
    grid-template-columns: 160px 1fr;
    gap: 20px;
  }
}

@media (max-width: 640px) {
  .movie-hero {
    grid-template-columns: 1fr;
  }

  .poster-wrap {
    max-width: 180px;
  }
}
</style>
