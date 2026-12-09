import { createApp } from 'vue'
import { createPinia } from 'pinia'
import ElementPlus from 'element-plus'
import zhCn from 'element-plus/es/locale/lang/zh-cn'
import 'element-plus/dist/index.css'

import App from './App.vue'
import router from './router'
import { setRouter } from './utils/navigation'

import './styles/index.css'

const app = createApp(App)

app.use(createPinia())
app.use(router)
app.use(ElementPlus, { locale: zhCn })

// request.js 里需要跳转登录页，但直接 import router 会形成循环依赖。
// 通过这个入口把 router 实例注入给工具模块。
setRouter(router)

app.mount('#app')
