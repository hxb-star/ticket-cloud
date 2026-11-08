package com.ticketcloud.common.demo;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * thenApply 和 thenCompose 的区别，对照示例。
 *
 * <p>直接运行 main 方法即可，不需要 Spring / 数据库 / 网络。</p>
 *
 * <p>先记住一句话：
 * thenApply = map（下一步是同步计算，返回普通值）
 * thenCompose = flatMap（下一步本身就是异步的，返回 Future）</p>
 */
public class CompletableFutureDemo {

    /* ========================= 0. 造几个假的“远程调用” ========================= */

    record User(long id, String name) {
    }

    record Order(long id, long userId, String item) {
    }

    private static final AtomicInteger THREAD_SEQ = new AtomicInteger();

    /** 模拟业务线程池，线程名 biz-N，方便在日志里看出任务跑在哪个线程 */
    private static final ExecutorService POOL = Executors.newFixedThreadPool(8, r -> {
        Thread t = new Thread(r, "biz-" + THREAD_SEQ.incrementAndGet());
        t.setDaemon(true);
        return t;
    });

    /** 模拟一次耗时 200ms 的 RPC 调用：根据 userId 查用户 */
    static CompletableFuture<User> findUser(long userId) {
        return CompletableFuture.supplyAsync(() -> {
            sleep(200);
            log("查用户完成, userId=" + userId);
            return new User(userId, "用户" + userId);
        }, POOL);
    }

    /** 模拟一次耗时 200ms 的 RPC 调用：根据 userId 查订单
     *  注意它的返回值是 CompletableFuture<Order>，不是 Order。 */
    static CompletableFuture<Order> findOrder(long userId) {
        return CompletableFuture.supplyAsync(() -> {
            sleep(200);
            log("查订单完成, userId=" + userId);
            return new Order(1000 + userId, userId, "流浪地球3");
        }, POOL);
    }

    /* ============================== main ============================== */

    public static void main(String[] args) {
        demo1_thenApply正常用法();
        demo2_thenApply套娃();
        demo3_thenCompose正常用法();
        demo4_反面教材();
        demo5_并发效果();
        demo6_异常传递();
        System.out.println("\n全部演示结束。");
        POOL.shutdown();
    }

    /* ============================== 示例 ============================== */

    private static void demo1_thenApply正常用法() {
        title("示例 1：thenApply —— 下一步是【同步计算】，直接算出值");

        String desc = findUser(1)
                .thenApply(user -> user.name() + " 买了什么")
                .join();

        System.out.println("结果：" + desc);
        System.out.println("解释：lambda 里只是拼了个字符串，返回的是 String，所以用 thenApply。");
        System.out.println("     thenApply 的签名是 Function<T, U>，U 是普通类型。");
    }

    private static void demo2_thenApply套娃() {
        title("示例 2：thenApply 里调了一个“返回 Future 的方法”，结果是套娃");

        CompletableFuture<CompletableFuture<Order>> nested =
                findUser(2).thenApply(user -> findOrder(user.id()));

        System.out.println("结果类型：" + nested.getClass().getSimpleName());
        // 要 join 两次才能拿到真正的值
        Order order = nested.join().join();
        System.out.println("两次 join 才拿到：" + order);
        System.out.println("解释：thenApply 把 lambda 的返回值原样包上一层，");
        System.out.println("     而 findOrder 返回的本身就是 Future，于是变成 Future<Future<Order>>。");
        System.out.println("     这就是和 Java 里 map / flatMap 一模一样的问题。");
    }

    private static void demo3_thenCompose正常用法() {
        title("示例 3：thenCompose —— 下一步【返回 Future】，自动拍平，只需一次 join");

        Order order = findUser(3)
                .thenCompose(user -> findOrder(user.id()))
                .join();

        System.out.println("结果：" + order);
        System.out.println("解释：thenCompose 的签名是 Function<T, CompletionStage<U>>，");
        System.out.println("     发现 lambda 返回的是 Future，就把里面那层拆掉，最终仍是 CompletableFuture<Order>。");
    }

    private static void demo4_反面教材() {
        title("示例 4：反面教材 —— 在 thenApply 里 join() 等异步调用");

        long cost = time(() -> {
            Order order = findUser(4)
                    .thenApply(user -> findOrder(user.id()).join()) // 在这里阻塞等待
                    .join();
            System.out.println("结果：" + order);
        });

        System.out.println("耗时：" + cost + "ms");
        System.out.println("解释：结果没错，但 biz 线程在 join() 处白白卡了 200ms。");
        System.out.println("     并发一上来，线程池会被这种写法占满。正确写法就是示例 3 的 thenCompose。");
    }

    private static void demo5_并发效果() {
        title("示例 5：thenCompose 串起来是【非阻塞】的，多条链路才能真正并发");

        long cost = time(() -> {
            CompletableFuture<Void> a = findUser(5)
                    .thenCompose(u -> findOrder(u.id()))
                    .thenApply(Order::item)
                    .thenAccept(item -> System.out.println("链路A：" + item));

            CompletableFuture<Void> b = findUser(6)
                    .thenCompose(u -> findOrder(u.id()))
                    .thenApply(Order::item)
                    .thenAccept(item -> System.out.println("链路B：" + item));

            CompletableFuture.allOf(a, b).join();
        });

        System.out.println("两条链路各 2 次 200ms RPC，总耗时：" + cost + "ms");
        System.out.println("解释：≈400ms 而不是 800ms。每步结束后线程就还给池了，A、B 两条链交错执行。");
        System.out.println("     如果写成示例 4 那种 join()，两条链就会互相抢线程，总耗时接近 800ms。");
    }

    private static void demo6_异常传递() {
        title("示例 6：异常传递方式两者完全一样（都会被包成 CompletionException）");

        String result = findUser(7)
                .thenApply(user -> {
                    throw new IllegalStateException("模拟业务异常");
                })
                .handle((value, ex) -> "被 handle 接住：" + ex.getCause().getMessage())
                .join();

        System.out.println(result);
        System.out.println("解释：thenApply 和 thenCompose 里抛异常，结果 future 都以");
        System.out.println("     CompletionException 完成，原异常放在 getCause() 里。");
    }

    /* ============================== 工具方法 ============================== */

    private static long time(Runnable r) {
        long start = System.nanoTime();
        r.run();
        return (System.nanoTime() - start) / 1_000_000;
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void log(String msg) {
        System.out.printf("  [%s] %s%n", Thread.currentThread().getName(), msg);
    }

    private static void title(String s) {
        System.out.println();
        System.out.println("=".repeat(72));
        System.out.println(s);
        System.out.println("=".repeat(72));
    }
}
