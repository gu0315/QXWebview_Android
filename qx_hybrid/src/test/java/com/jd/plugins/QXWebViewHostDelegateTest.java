package com.jd.plugins;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.fail;

import java.util.Collections;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import kotlin.Unit;
import kotlin.jvm.functions.Function1;
import org.junit.Test;

public class QXWebViewHostDelegateTest {
    @Test
    public void javaHostCanImplementOnlyCustomMethod() {
        Map<String, String> pageParams = Collections.singletonMap("from", "h5");
        Object hostResult = new Object();
        AtomicReference<Object> result = new AtomicReference<>();
        QXWebViewHostDelegate delegate = (methodName, params, completion) -> {
            assertEquals("openPage", methodName);
            assertEquals("app://test", params.get("url"));
            assertSame(pageParams, params.get("params"));
            completion.invoke(hostResult);
        };

        delegate.webViewRequestOpenPage("app://test", pageParams, value -> {
            result.set(value);
            return Unit.INSTANCE;
        });

        assertSame(hostResult, result.get());
    }

    @Test
    public void existingJavaOverrideStillHandlesOpenPage() {
        Object hostResult = new Object();
        AtomicReference<Object> result = new AtomicReference<>();
        QXWebViewHostDelegate delegate = new QXWebViewHostDelegate() {
            @Override
            public void webViewRequestOpenPage(
                    String url, Map<?, ?> params, Function1<Object, Unit> completion) {
                completion.invoke(hostResult);
            }

            @Override
            public void webViewRequestCustomMethod(
                    String methodName, Map<String, ?> params, Function1<Object, Unit> completion) {
                fail("An explicit page handler should take precedence");
            }
        };

        delegate.webViewRequestOpenPage("app://test", null, value -> {
            result.set(value);
            return Unit.INSTANCE;
        });

        assertSame(hostResult, result.get());
    }
}
