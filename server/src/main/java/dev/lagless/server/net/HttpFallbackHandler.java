package dev.lagless.server.net;

import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.handler.codec.http.DefaultFullHttpResponse;
import io.netty.handler.codec.http.FullHttpRequest;
import io.netty.handler.codec.http.FullHttpResponse;
import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpResponseStatus;
import java.nio.charset.StandardCharsets;

/**
 * Handles plain HTTP requests that are not a WebSocket upgrade to /ws: a health check at
 * /health (hosting platforms use it to know the server is alive), the built client (Stage 6,
 * see {@link StaticFiles}), and 404 for anything else. Runs on a Netty thread and never
 * touches the disk.
 */
public final class HttpFallbackHandler extends SimpleChannelInboundHandler<FullHttpRequest> {
    private final StaticFiles files;

    public HttpFallbackHandler(StaticFiles files) {
        this.files = files;
    }

    @Override
    protected void channelRead0(ChannelHandlerContext ctx, FullHttpRequest req) {
        boolean head = req.method().equals(HttpMethod.HEAD);
        if (!req.method().equals(HttpMethod.GET) && !head) {
            send(ctx, req, HttpResponseStatus.METHOD_NOT_ALLOWED, text("method not allowed"), "text/plain; charset=utf-8", "no-store", head);
            return;
        }
        if (req.uri().equals("/health")) {
            send(ctx, req, HttpResponseStatus.OK, text("ok"), "text/plain; charset=utf-8", "no-store", head);
            return;
        }
        StaticFiles.Asset a = files.get(req.uri());
        if (a == null) {
            send(ctx, req, HttpResponseStatus.NOT_FOUND, text("not found"), "text/plain; charset=utf-8", "no-store", head);
        } else {
            send(ctx, req, HttpResponseStatus.OK, a.body(), a.contentType(), a.cacheControl(), head);
        }
    }

    private static byte[] text(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    private static void send(ChannelHandlerContext ctx, FullHttpRequest req, HttpResponseStatus status,
            byte[] body, String type, String cache, boolean head) {
        FullHttpResponse res = new DefaultFullHttpResponse(req.protocolVersion(), status,
                head ? Unpooled.EMPTY_BUFFER : Unpooled.wrappedBuffer(body));
        res.headers().set(HttpHeaderNames.CONTENT_TYPE, type);
        res.headers().setInt(HttpHeaderNames.CONTENT_LENGTH, body.length);
        res.headers().set(HttpHeaderNames.CACHE_CONTROL, cache);
        res.headers().set("X-Content-Type-Options", "nosniff");
        ctx.writeAndFlush(res).addListener(ChannelFutureListener.CLOSE);
    }
}
