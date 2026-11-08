# ticket_cloud 前端（用户购票端）

Vue 3 + Vite + TypeScript + Element Plus + Pinia。

## 开发

后端需要先启动（网关 8080）：

```bash
cd ..                      # 回到 ticket_cloud
./scripts/start-infra.sh --with-observability
./scripts/start-services.sh

cd frontend
npm install
npm run dev                # http://127.0.0.1:5173
```

开发环境浏览器只请求同源 `/api`，由 Vite 代理转到 `http://127.0.0.1:8080`。
后端没有配置 CORS，**不要**在代码里直接写 `http://127.0.0.1:8080`。

## 构建

```bash
npm run build              # vue-tsc 类型检查 + 打包到 dist/
npm run preview            # 预览构建产物（同样带 /api 代理）
```

## 生产部署

前端与 API 必须同源。Nginx 示例：

```nginx
server {
  listen 80;
  root /usr/share/nginx/html;

  # SPA fallback：刷新 /orders 这类子路由时返回 index.html
  location / {
    try_files $uri $uri/ /index.html;
  }

  # 保留完整路径，不能 rewrite 掉 /api
  location /api/ {
    proxy_pass http://127.0.0.1:8080;
    proxy_set_header Host $host;
    proxy_set_header X-Real-IP $remote_addr;
  }
}
```

## 目录

```
src/
├── api/           axios 封装与接口函数
├── types/         后端 DTO 与视图模型
├── stores/        auth、场次缓存
├── router/        路由与守卫
├── layouts/       主布局、登录布局
├── views/         页面
├── components/    复用组件
├── composables/   异步状态、倒计时、座位网格、订单拼装
├── utils/         格式化、状态映射、token、校验
└── styles/        设计变量与全局样式
```

## 已知限制

- 后端没有余额接口，个人中心不显示余额。
- 后端没有用户取消订单接口，只能等待 15 分钟自动取消或完成支付。
- 后端没有海报与简介字段，影片海报由前端按 id 生成。
- 通知数据在 Redis 里，没有读取接口，前端不展示通知中心。
