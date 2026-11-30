# ticket_cloud 前端（用户购票端 + 管理后台）

Vue 3 + Vite + JavaScript + Element Plus + Pinia。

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
npm run build              # 打包到 dist/
npm run preview            # 预览构建产物（同样带 /api 代理）
```

## 管理后台

- 入口：`/admin`
- 账号：`alice / 123456`（超级管理员）
- 前台 Header 只在当前账号有后台权限时显示「后台管理」入口。
- 角色与权限由后端 `/api/admin/role/list`、`/api/admin/user/list` 返回；
  角色变更后需要重新登录才会生效。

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
├── api/           axios 封装与接口函数（含后台 admin.js）
├── stores/        auth、场次缓存
├── router/        路由与守卫
├── layouts/       主布局、登录布局、管理后台布局
├── views/         页面（admin/ 下为后台页面）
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
