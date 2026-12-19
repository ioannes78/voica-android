package io.github.ioannes78.voica

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.widget.TextView

/** Deliberately no AppContainer, native owner, model install or background startup. */
class CoreQaPreflightApplication : Application()

/** CQ5 read-only identity surface, not product QA or execution authorization. */
class CoreQaPreflightActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        check(CoreQaPolicy.isCoreQa(packageName))
        setContentView(TextView(this).apply {
            setPadding(32, 48, 32, 32)
            textSize = 16f
            text = "闻知 CoreQA / 只读预检\n\n包名：$packageName\n源码：${BuildConfig.GIT_SHA}\n\n产品容器未启动；不加载模型，不执行推理，不访问原 QA 数据。\n真机验收与产品执行仍需另行授权。"
        })
    }
}
