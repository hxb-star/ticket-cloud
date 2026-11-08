<script setup lang="ts">
</script>

<template>
  <div class="auth-layout">
    <section class="auth-brand">
      <router-link to="/" class="back-home">← 返回首页</router-link>
      <div class="brand-copy">
        <div class="brand-mark">T</div>
        <h1>Ticket Cloud</h1>
        <p>在线选座购票 · 微服务演练项目</p>
      </div>
      <div class="brand-foot">Spring Cloud · Nacos · Sentinel · Seata · Kafka</div>
    </section>

    <section class="auth-panel">
      <div class="auth-card">
        <router-view />
      </div>
    </section>
  </div>
</template>

<style scoped>
.auth-layout {
  min-height: 100vh;
  display: grid;
  grid-template-columns: 1.1fr 1fr;
}

.auth-brand {
  position: relative;
  display: flex;
  flex-direction: column;
  justify-content: space-between;
  padding: 40px 48px;
  color: #fff;
  background:
    radial-gradient(circle at 20% 20%, rgba(230, 162, 60, 0.28), transparent 45%),
    radial-gradient(circle at 80% 75%, rgba(63, 127, 214, 0.22), transparent 50%),
    #14161a;
}

.back-home {
  align-self: flex-start;
  color: rgba(255, 255, 255, 0.72);
  font-size: 14px;
  transition: color 0.2s;
}

.back-home:hover {
  color: #fff;
}

.brand-copy h1 {
  font-size: clamp(32px, 4vw, 48px);
  letter-spacing: -0.02em;
  margin: 16px 0 8px;
}

.brand-copy p {
  color: rgba(255, 255, 255, 0.62);
}

.brand-mark {
  width: 56px;
  height: 56px;
  display: grid;
  place-items: center;
  border-radius: 16px;
  background: var(--tc-brand);
  color: #14161a;
  font-size: 28px;
  font-weight: 800;
}

.brand-foot {
  color: rgba(255, 255, 255, 0.4);
  font-size: 13px;
  letter-spacing: 0.04em;
}

.auth-panel {
  display: grid;
  place-items: center;
  padding: 40px 24px;
  background: var(--tc-surface);
}

.auth-card {
  width: 100%;
  max-width: 400px;
}

@media (max-width: 900px) {
  .auth-layout {
    grid-template-columns: 1fr;
  }

  .auth-brand {
    padding: 24px;
    min-height: 180px;
  }

  .brand-foot {
    display: none;
  }
}
</style>
