package me.rerere.rikkahub.data.datastore

import me.rerere.ai.provider.ProviderSetting
import kotlin.uuid.Uuid

/** 提供商类别，只用于提供商列表筛选。按 id 查出来，不写进设置，调整分类不需要迁移数据 */
enum class ProviderCategory {
    /** 模型厂商自己的 API */
    OFFICIAL,

    /** 云平台和聚合网关 */
    AGGREGATOR,

    /** 第三方站点 */
    THIRD_PARTY,

    /** 用户自己添加的 */
    CUSTOM,
}

// 新增内置提供商时要在这里登记，漏掉会被 ProviderCategoryTest 拦下
private val BUILT_IN_PROVIDER_CATEGORIES: Map<Uuid, ProviderCategory> = buildMap {
    fun register(category: ProviderCategory, vararg ids: Uuid) = ids.forEach { put(it, category) }

    register(
        ProviderCategory.OFFICIAL,
        Uuid.parse("1eeea727-9ee5-4cae-93e6-6fb01a4d051e"), // OpenAI
        Uuid.parse("6ab18148-c138-4394-a46f-1cd8c8ceaa6d"), // Gemini
        DEEPSEEK_PROVIDER_ID,
        Uuid.parse("d6c4d8c6-3f62-4ca9-a6f3-7ade6b15ecc3"), // 月之暗面
        Uuid.parse("3bc40dc1-b11a-46fa-863b-6306971223be"), // 智谱AI开放平台
        Uuid.parse("f4f8870e-82d3-495b-9b64-d58e508b3b2c"), // 阶跃星辰
        Uuid.parse("ef5d149b-8e34-404b-818c-6ec242e5c3c5"), // 腾讯Hunyuan
        Uuid.parse("ff3cde7e-0f65-43d7-8fb2-6475c99f5990"), // xAI
        Uuid.parse("b4deabea-20fb-4101-a74c-65679c7e4754"), // MiniMax
        Uuid.parse("a2bafe83-eaf8-47bf-a8c7-3dd82d89f637"), // MIMO
    )
    register(
        ProviderCategory.AGGREGATOR,
        Uuid.parse("56a94d29-c88b-41c5-8e09-38a7612d6cf8"), // 硅基流动
        Uuid.parse("d5734028-d39b-4d41-9841-fd648d65440e"), // OpenRouter
        Uuid.parse("386e0f29-8228-4512-affe-8fd8add82d88"), // Vercel AI Gateway
        Uuid.parse("f76cae46-069a-4334-ab8e-224e4979e58c"), // 阿里云百炼
        Uuid.parse("3dfd6f9b-f9d9-417f-80c1-ff8d77184191"), // 火山引擎
        Uuid.parse("da93779f-3956-48cc-82ef-67bb482eaaf7"), // 302.AI
    )
    register(
        ProviderCategory.THIRD_PARTY,
        Uuid.parse("e7277f61-a8e2-47ae-9591-4cd4872754e4"), // 新希望
        Uuid.parse("2a05506f-3a59-450a-a493-33a82bc85a81"), // APIMart
        Uuid.parse("afbc54ad-807e-4455-9594-7d7a546356ad"), // MaruCode
        Uuid.parse("3de58b04-7ac6-4f25-8880-2e2638aeb1d6"), // STA1N API
        Uuid.parse("66b91691-6ea3-43d5-9cbf-256adf719206"), // 小力孩文游AI
        Uuid.parse("228e2443-f3bb-4222-970c-2c800aff514d"), // 钠API
        SEAN_AI_PROVIDER_ID,
        Uuid.parse("12570f38-c170-4ef6-b92c-d02f5646902a"), // 砂糖酒馆
    )
}

val ProviderSetting.category: ProviderCategory
    get() = BUILT_IN_PROVIDER_CATEGORIES[id] ?: ProviderCategory.CUSTOM
