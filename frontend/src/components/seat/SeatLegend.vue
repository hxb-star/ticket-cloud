<template>
  <div class="legend">
    <span class="legend-item">
      <span class="swatch is-available" aria-hidden="true" />
      可选
    </span>
    <span class="legend-item">
      <span class="swatch is-selected" aria-hidden="true" />
      已选
    </span>
    <span class="legend-item">
      <span class="swatch is-locked" aria-hidden="true" />
      已锁
    </span>
    <span class="legend-item">
      <span class="swatch is-sold" aria-hidden="true" />
      已售
    </span>
  </div>
</template>

<style scoped>
.legend {
  display: flex;
  flex-wrap: wrap;
  gap: 18px;
  color: var(--tc-ink-2);
  font-size: 13px;
}

.legend-item {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}

.swatch {
  width: 16px;
  height: 16px;
  border-radius: 5px;
  border: 1px solid transparent;
}

.swatch.is-available {
  background: #e8eef7;
}

.swatch.is-selected {
  background: var(--tc-brand);
  border-color: var(--tc-brand-dark);
}

.swatch.is-locked,
.swatch.is-sold {
  background: #ececf0;
}
</style>
