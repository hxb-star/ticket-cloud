<template>
  <footer class="app-footer">
    <div class="tc-container footer-inner">
      <span>Ticket Cloud · 微服务学习项目</span>
      <span class="footer-tech">
        Spring Cloud / Nacos / Sentinel / Seata / Kafka / ELK
      </span>
    </div>
  </footer>
</template>

<style scoped>
.app-footer {
  border-top: 1px solid var(--tc-line);
  background: var(--tc-surface);
}

.footer-inner {
  min-height: 64px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  color: var(--tc-ink-3);
  font-size: 13px;
}

.footer-tech {
  text-align: right;
}

@media (max-width: 640px) {
  .footer-inner {
    flex-direction: column;
    justify-content: center;
    padding: 16px;
  }

  .footer-tech {
    text-align: center;
  }
}
</style>
