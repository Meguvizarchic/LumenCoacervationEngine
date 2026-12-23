// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.sample

import android.app.Dialog
import android.graphics.Typeface
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.SimpleItemAnimator
import com.lumen.coacervation.engine.controls.LumenReorderCallback
import com.lumen.coacervation.engine.motion.reorder.ReorderDepthMotion
import com.lumen.coacervation.engine.controls.ReorderMotion
import com.lumen.coacervation.engine.host.LumenControlShadow
import com.lumen.coacervation.engine.interaction.ElasticInteractionController
import com.lumen.coacervation.engine.model.LumenPalette
import com.lumen.coacervation.engine.motion.MicroMotion
import com.lumen.coacervation.engine.motion.pager.LumenInlinePager
import com.lumen.coacervation.engine.motion.pager.LumenPagePager
import com.lumen.coacervation.engine.motion.pager.LumenPageScrollView
import com.lumen.coacervation.engine.controls.LumenControls
import com.lumen.coacervation.engine.motion.expansion.SectionExpansionController
import com.lumen.coacervation.engine.morph.LumenMorphTile
import com.lumen.coacervation.engine.motion.modal.ModalAnchorStyle
import com.lumen.coacervation.engine.motion.modal.ModalSubPanelOrigin
import com.lumen.coacervation.engine.widget.CoverableRippleDrawable
import com.lumen.coacervation.engine.widget.LumenSegmentScrubBar
import com.lumen.coacervation.engine.widget.LumenSlider
import com.lumen.coacervation.engine.widget.LumenSliderAppearance
import com.lumen.coacervation.engine.widget.LumenSliderRange
import com.lumen.coacervation.engine.widget.LumenSlidingSelection
import com.lumen.coacervation.engine.widget.NavigationBarColors

// ---------------- §13 弹窗的打开与关闭 ----------------

/** 面板标题：**必须是容器的第一个子 View**，与来源条目标题同文字时做标题迁移（§13.3）。 */
private fun SampleActivity.panelTitle(text: String) = TextView(this).apply {
    this.text = text
    textSize = 18f
    typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    setTextColor(lumen.palette.textPrimary)
}

private fun SampleActivity.panelText(text: String) = TextView(this).apply {
    this.text = text
    textSize = 14f
    setTextColor(lumen.palette.textSecondary)
    setPadding(0, dp(10), 0, 0)
}

private fun SampleActivity.panelAction(text: String, onClick: () -> Unit) = TextView(this).apply {
    this.text = text
    gravity = Gravity.CENTER
    setPadding(dp(16), dp(12), dp(16), dp(12))
    lumen.styleActionButton(this, filled = false)
    setOnClickListener { onClick() }
}

private fun SampleActivity.actionParams() = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) }

/**
 * 读数行高度锁定（拖动时每帧 `setText` 的单行读数专用）。
 *
 * `TextView.checkForRelayout()` 在宽或高为 `WRAP_CONTENT` 时必定 `requestLayout()`，沿父链冒到
 * `ViewRootImpl` 触发整树 measure/layout 与窗口级 `OnGlobalLayout`（引擎的采样组随之整组置脏）。
 * 首帧布局后把 `layoutParams.height` 写成实测高度（**只改字段、不 `requestLayout()`**，这一帧已经按
 * 实测高度排完，写成确定值不改变任何可见结果），之后 `setText` 只重绘这一行。
 *
 * 只用于**明确单行**的读数（数值、短标题）：多行诊断串不要用。宽度变化（旋转、分屏、窗口内边距变化）时
 * 先放回 `WRAP_CONTENT` 重排一次再按新宽度重新锁定；文案变长到超过锁定高度时同样放回重排一次，不会截断。
 *
 * 前提：父容器必须是竖向 `LinearLayout`（宽 `MATCH_PARENT`、高 `WRAP_CONTENT`）。只有宽高都不是
 * `WRAP_CONTENT` 时 `checkForRelayout()` 才不再 `requestLayout()`；放进横向容器会让宽度变成 `WRAP_CONTENT`，
 * 优化失效且每次改文案仍会多量一次。
 */
internal fun TextView.lockReadoutHeight() {
    var lockedHeight = 0
    addOnLayoutChangeListener(object : View.OnLayoutChangeListener {
        override fun onLayoutChange(v: View, l: Int, t: Int, r: Int, b: Int, ol: Int, ot: Int, or: Int, ob: Int) {
            val params = layoutParams ?: return
            if (height <= 0) return
            if (r - l != or - ol && params.height != ViewGroup.LayoutParams.WRAP_CONTENT) {
                // 宽度变了（旋转、分屏、窗口内边距）：放回 WRAP_CONTENT 按新宽度重新量一次再锁。
                params.height = ViewGroup.LayoutParams.WRAP_CONTENT
                lockedHeight = 0
                requestLayout()
                return
            }
            if (params.height != lockedHeight) {
                params.height = height
                lockedHeight = height
            }
        }
    })
    // 文案变长到需要更多行时放回 WRAP_CONTENT 重排一次：宁可多排一帧，也绝不截断读数。
    addTextChangedListener(object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
        override fun afterTextChanged(s: Editable?) {
            val params = layoutParams ?: return
            val locked = lockedHeight
            if (locked <= 0 || params.height != locked || width <= 0) return
            // 锁定后 setText 不再 requestLayout，measure 看到相同 spec 会直接跳过 onMeasure、沿用旧的
            // measuredHeight，兜底从第二帧起就失效。先 forceLayout 强制重新量一次（只作用于本 View）。
            forceLayout()
            measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            if (measuredHeight > locked) {
                params.height = ViewGroup.LayoutParams.WRAP_CONTENT
                lockedHeight = 0
                requestLayout()
            }
        }
    })
}

/** §13.1 条目 → 卡片形变。关闭一律走 modals.dismiss（锚点弹窗自动走收起形变）。 */
internal fun SampleActivity.showMorphPanel(anchor: View) {
    val dialog = Dialog(this)
    val container = modals.createContainer()
    container.addView(panelTitle("形变面板"))
    container.addView(panelText("这张卡片从你点的那一行长出来：outline 从条目的位置与圆角长到这里，标题文字跟着平移。"))
    // §13.4 覆盖式子面板：在父面板里的控件被点击的那一刻抓取两张矩形。
    container.addView(LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, dp(12), 0, 0)
        addView(TextView(context).apply {
            text = "子面板从 ⓘ 长出来，盖住这张卡片"
            textSize = 14f
            setTextColor(lumen.palette.textPrimary)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        addView(TextView(context).apply {
            text = "ⓘ"
            textSize = 20f
            gravity = Gravity.CENTER
            setTextColor(lumen.palette.primary)
            setPadding(dp(10), dp(10), dp(10), dp(10))
            foreground = CoverableRippleDrawable.rounded(lumen.palette, dp(20).toFloat())
            isClickable = true
            setOnClickListener { source -> showSubPanel(modals.captureSubPanel(dialog, container, source)) }
        })
    })
    container.addView(panelAction("关闭") { modals.dismiss(dialog, container) }, actionParams())
    modals.present(dialog, container, anchor = anchor)
}

/** §13.4 覆盖式子面板：父面板不关；子面板里"去别处"的动作与自己的退场并行收起父面板。 */
private fun SampleActivity.showSubPanel(origin: ModalSubPanelOrigin) {
    val dialog = Dialog(this)
    val container = modals.createContainer()
    container.addView(panelTitle("子面板"))
    container.addView(panelText("展开端正好盖住父面板；收起时父面板重新露出来，背板压暗保持不变。"))
    container.addView(panelAction("打开第三张面板") {
        // 这一步会开新弹窗，父面板留不住（新弹窗呈现时会硬关当前弹窗）：两张一起收。
        modals.dismissParent(origin)
        modals.dismiss(dialog, container) { showPlainPanel() }
    }, actionParams())
    // 盖住父面板时卡片被抬到父面板的高度：用一条 weight 占位把空档收到关闭行上方，关闭行贴着卡片底边。
    container.addView(View(this), LinearLayout.LayoutParams(-1, 0, 1f))
    container.addView(panelAction("返回") { modals.dismiss(dialog, container) }, actionParams())
    modals.presentSubPanel(origin, dialog, container)
}

/** 没有来源 View 的弹窗：居中缩放入场、缩放淡出退场。 */
private fun SampleActivity.showPlainPanel() {
    val dialog = Dialog(this)
    val container = modals.createContainer()
    container.addView(panelTitle("第三张面板"))
    container.addView(panelText("由流程触发、没有来源控件的面板保持居中缩放入场。系统返回（手势与三键）都会走同一退场。"))
    container.addView(panelAction("好") { modals.dismiss(dialog, container) }, actionParams())
    modals.present(dialog, container)
}

/** §13.2 锚定气泡：正文逐行链式浮现（相邻行恒定重叠 50%），来源图标图案全程守恒。 */
internal fun SampleActivity.showAboutBubble(icon: View) {
    val dialog = Dialog(this)
    val container = modals.createContainer()
    container.addView(panelTitle("关于凝光视效引擎"))
    listOf("柔光与高级材质两套表面", "长按拖动形变与触点高光", "可打断的翻页与形变", "弹窗与全屏页的打开和关闭")
        .forEach { container.addView(panelText("· $it")) }
    container.addView(panelAction("关闭") { modals.dismiss(dialog, container) }, actionParams())
    modals.present(dialog, container, anchor = icon, anchorStyle = ModalAnchorStyle.BUBBLE)
}

// ---------------- 页面 2：动效 ----------------

internal fun SampleActivity.buildMotionPage(content: LinearLayout, palette: LumenPalette) {
    content.addView(caption("左右滑动或点底栏切页：翻页可随时被新手势接住，标题与文字按离手指远近链式跟随（§13.6）。"))

    // 液态形变专用测试件：固定 2 格外层，内部 1 格 ↔ 2 格；可调项在设置页「液态形变」。
    val morphTile = LumenMorphTile(this).apply {
        tag = ElasticInteractionController.EXCLUDED_TAG
        configure(palette, tuning.current, tuning.morph)
        setContent(getDrawable(android.R.drawable.ic_menu_compass), "液态形变")
    }
    content.addView(LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(18), dp(16), dp(18), dp(16))
        background = lumen.cardBackground(palette.surface)
        clipChildren = false
        clipToPadding = false
        addView(TextView(context).apply {
            text = "液态形变：点按 1 格 ↔ 2 格"
            textSize = 16f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(palette.textPrimary)
        })
        addView(TextView(context).apply {
            text = "宽度、圆角、内容三条弹簧独立；圆角/内容错峰形成液滴挤出感。"
            textSize = 13f
            setTextColor(palette.textSecondary)
            setPadding(0, dp(4), 0, 0)
        })
        addView(morphTile, LinearLayout.LayoutParams(-1, dp(160)).apply { topMargin = dp(14) })
    }, cardParams())

    // §13.7 手风琴：单一进度弹簧驱动卡片裁剪、行级联与兄弟滑行；展开到一半收起会从中间态倒带。
    val accordionContent = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        visibility = View.GONE
        setPadding(dp(18), 0, dp(18), dp(16))
        repeat(4) { index ->
            addView(LinearLayout(this@buildMotionPage).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16), dp(12), dp(16), dp(12))
                background = lumen.cardBackground(ColorUtils.blendARGB(palette.surface, palette.primary,
                    .025f * (index + 1)), 12f)
                addView(panelTitle("第 ${index + 1} 张 · 子条目"))
                addView(panelText("展开逐张抽出，收起叠回父级下方"))
            }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
        }
    }
    val chevron = TextView(this).apply {
        text = "⌄"
        textSize = 20f
        setTextColor(palette.textSecondary)
    }
    val accordion = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = lumen.cardBackground(palette.surface)
    }
    lateinit var expansion: SectionExpansionController
    val accordionHeader = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(18), dp(16), dp(18), dp(16))
        foreground = CoverableRippleDrawable.rounded(palette, dp(15).toFloat())
        isClickable = true
        // 可展开标题同样参与长按弹性，不要打 EXCLUDED_TAG（§12.2）。
        addView(TextView(context).apply {
            text = "手风琴（点按展开/收起，可随时打断）"
            textSize = 16f
            setTextColor(palette.textPrimary)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        addView(chevron)
        setOnClickListener { expansion.setExpanded(!expansion.expanded) }
    }
    accordion.addView(accordionHeader)
    accordion.addView(accordionContent, LinearLayout.LayoutParams(-1, -2))
    content.addView(accordion, cardParams())
    expansion = SectionExpansionController(accordion, accordionContent, chevron, density,
        notifyPositionChanged = { lumen.notifyPositionChanged() }, recoil = true)

    content.addView(caption("多级手风琴拖动对照：展开第一级后，长按首级标题向下拖动；再长按第二级标题对照。"))
    content.addView(buildNestedDragCard(palette), cardParams().apply {
        val inset = (resources.displayMetrics.widthPixels * .06f).toInt().coerceAtLeast(dp(12))
        leftMargin = inset; rightMargin = inset
        // 与次级卡片同样留出间距：默认邻居策略下紧贴说明文字会让向上行程为 0。
        topMargin = dp(12)
    })

    // §12.4 分段档位条：轻点切换、按住拖动滑块跟手、松手弹簧吸附；自管触摸，不参与全局弹性。
    val scrubDescription = panelText("当前档位：标准")
    val scrub = LumenSegmentScrubBar(this, null).apply {
        tag = ElasticInteractionController.EXCLUDED_TAG
        // 5 段：来源工程的档位条会把第 5 段静默丢掉（§15.1）。
        val labels = listOf("关", "精简", "标准", "详细", "全部")
        configure(
            labels = labels,
            colors = NavigationBarColors(text = palette.textSecondary, selectedText = palette.primary, highlight = palette.primary),
            thumbBackground = lumen.chromeOverlayBackground(palette.surface, 18f, selected = true),
            trackBackground = lumen.surface(palette.surface, 20f, com.lumen.coacervation.engine.model.SurfaceRole.SELECTED_ITEM),
            selectedIndex = 2
        ) { index -> MicroMotion.swapText(scrubDescription, "当前档位：${labels[index]}") }
        // 轨道上贴的是引擎表面：拖动、落位弹动每一帧位移都要通知，否则采样原点滞后、松手才跳变（§4）。
        onVisualMovement = { lumen.notifySurfaceTransformChanged(it) }
    }
    content.addView(LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(18), dp(16), dp(18), dp(16))
        background = lumen.cardBackground(palette.surface)
        // 档位条按压会放大、拖动会位移：直接宿主放行两层裁剪（§12.3）。
        clipChildren = false
        clipToPadding = false
        addView(scrub, LinearLayout.LayoutParams(-1, -2))
        addView(scrubDescription)
    }, cardParams())

    content.addView(caption("内联分页：点分段、在滑块上按住左右拖动，或在卡片内左右滑动；只有局部内容翻页，文字从顶部逐层跟随。"))
    val inlinePager = LumenInlinePager(this).apply {
        contentDescription = "内联权限分页"
        switchParts = { LumenControls.switchParts(it) ?: LumenPagePager.frameworkSwitchParts(it) }
        onPositionChanged = { lumen.notifyPositionChanged() }
    }
    val inlineTitles = ArrayList<View>()
    val labels = listOf("按权限", "按插件", "按来源")
    var settledByScrub = false
    val slider = LumenSegmentScrubBar(this, null).apply {
        // 自带手势的控件：长按拖动时外层卡片照常下沉、跟手、拉伸，滑块自己的拖动不被打断。
        tag = ElasticInteractionController.COOPERATIVE_TAG
        configure(
            labels = labels,
            colors = NavigationBarColors(text = palette.textSecondary, selectedText = palette.primary, highlight = palette.primary),
            thumbBackground = lumen.chromeOverlayBackground(palette.surface, 18f, selected = true),
            trackBackground = lumen.surface(palette.surface, 20f, com.lumen.coacervation.engine.model.SurfaceRole.SELECTED_ITEM),
            selectedIndex = 0
        ) { index -> if (settledByScrub) settledByScrub = false else inlinePager.selectPage(index) }
        onScrubStart = { inlinePager.beginScrub() }
        onScrub = LumenSegmentScrubBar.OnScrubListener { inlinePager.scrubTo(it) }
        onScrubEnd = { _, velocity ->
            settledByScrub = true
            inlinePager.endScrub(velocity)
            // 这次松手的提交回调（若有）在同一个调用栈里紧随其后；整段手势处理完再复位，
            // 拖回原段（没有提交回调）时也不会把下一次点按吞掉。
            post { settledByScrub = false }
        }
        // 轨道上贴的是引擎表面：拖动、落位弹动每一帧位移都要通知（§4）。
        onVisualMovement = { lumen.notifySurfaceTransformChanged(it) }
    }
    val rows = listOf(
        listOf("L0 · 被动声明" to "内容规则与主题", "L1 · 内容过滤" to "弹幕与评论", "L2 · 宿主适配" to "Hook 注册与运行状态"),
        listOf("主题插件" to "已授权：主题与外观", "过滤插件" to "已授权：弹幕与评论", "适配插件" to "已授权：宿主适配"),
        listOf("本地规则" to "来自应用内设置", "随包规则" to "来自插件包", "云端规则" to "来自远端同步")
    )
    rows.forEachIndexed { index, entries ->
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(12), dp(8), dp(12))
        }
        val heading = panelTitle(labels[index])
        inlineTitles += heading
        page.addView(heading)
        entries.forEach { (title, summary) ->
            page.addView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16), dp(12), dp(16), dp(12))
                background = lumen.cardBackground(palette.surface)
                addView(panelTitle(title))
                addView(panelText(summary))
            }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
        }
        inlinePager.addView(LumenPageScrollView(this, {}, {}).apply {
            isFillViewport = true
            onScrollPositionChanged = lumen::notifyScrollPositionChanged
            addView(page, ViewGroup.LayoutParams(-1, -2))
        }, FrameLayout.LayoutParams(-1, -1))
    }
    inlinePager.headings = inlineTitles
    inlinePager.onPageSelected = { slider.setSelectedIndex(it) }
    content.addView(LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(18), dp(16), dp(18), dp(16))
        background = lumen.cardBackground(palette.surface)
        // 滑块落位会冲出自身边界、整张卡片长按形变也会画到外面：直接宿主放行两层裁剪（§12.3）。
        clipChildren = false
        clipToPadding = false
        addView(slider, LinearLayout.LayoutParams(-1, -2))
    }, cardParams())
    content.addView(inlinePager, LinearLayout.LayoutParams(-1, dp(300)))

    // 亮度条式滑块：跟随窗口材质（柔光 / Liquid）；引擎自动排除长按弹性，不需要 EXCLUDED_TAG。
    // 单行读数：锁定高度后拖动时每帧 setText 不再触发整树重排。
    val sliderDescription = panelText("亮度：60%").apply { lockReadoutHeight() }
    content.addView(LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(18), dp(16), dp(18), dp(16))
        background = lumen.cardBackground(palette.surface)
        // 按压放大与两端拉伸画到滑块边界外：直接宿主放行两层裁剪（§12.3）。
        clipChildren = false
        clipToPadding = false
        addView(LumenSlider(this@buildMotionPage).apply {
            contentDescription = "亮度"
            configure(LumenSliderRange(0f, 100f), palette, LumenSliderAppearance.Skin(lumen), value = 60f)
            setOnValueChangeListener { _, v, _ -> sliderDescription.text = "亮度：${v.toInt()}%" }
        }, LinearLayout.LayoutParams(-1, -2))
        addView(sliderDescription)
    }, cardParams())

    // §13.9 微动效：文字切换、角标、显隐过渡、提示条。
    val swapTarget = panelText("文字切换：点下面的按钮")
    val badge = TextView(this).apply {
        text = "NEW"
        textSize = 10f
        setTextColor(palette.onPrimary)
        setPadding(dp(6), dp(2), dp(6), dp(2))
        background = android.graphics.drawable.GradientDrawable().apply {
            cornerRadius = dp(8).toFloat()
            setColor(palette.primary)
        }
        visibility = View.INVISIBLE
    }
    val collapsible = panelText("这一行由显隐过渡控制：父容器用 ChangeBounds + Fade 让位。")
    val micro = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(18), dp(16), dp(18), dp(16))
        background = lumen.cardBackground(palette.surface)
        // 软阴影与按压放大都会画到子 View 边界之外：宿主放行两层裁剪（§5.6、§12.3）。
        clipChildren = false
        clipToPadding = false
        addView(swapTarget)
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(8), 0, 0)
            addView(panelText("角标："))
            addView(badge, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(8) })
        })
        addView(collapsible)
    }
    var swapIndex = 0
    micro.addView(panelAction("切换文字") {
        swapIndex++
        MicroMotion.swapText(swapTarget, if (swapIndex % 2 == 1) "文字切换：淡出、换字、再淡入" else "文字切换：连续点只保留最新文案")
    }, actionParams())
    micro.addView(panelAction("显示/隐藏角标") {
        if (badge.visibility == View.VISIBLE) MicroMotion.hideBadge(badge) else MicroMotion.showBadge(badge)
    }, actionParams())
    micro.addView(panelAction("显示/隐藏上面那一行") {
        MicroMotion.setVisible(micro, collapsible, collapsible.visibility != View.VISIBLE)
    }, actionParams())
    content.addView(micro, cardParams())

    // §13.11 选中框连贯滑动（来源工程 JEV 灵敏度面板）：点新选项时选中框从旧行滑到新行，位置与高度一起插值；
    // 滑动途中再点别的行，从当前位置与速度续接。行高不一：长说明会折行，选中框按行的实际高度伸缩。
    content.addView(buildSlidingChoiceCard(palette), cardParams())

    // §13.8 定位并高亮：滚到本页最后一张卡片，到位后闪一次高亮。
    val farTarget = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(18), dp(16), dp(18), dp(16))
        background = lumen.cardBackground(palette.surface)
        addView(panelText("我是定位目标：滚到这里后闪一次高亮。"))
    }
    content.addView(panelAction("定位到页底的目标") {
        val scroll = scrolls[pager.selectedPage]
        reveal.reveal(scroll, farTarget, topOffsetPx = dp(84) + dp(28))
    }, cardParams())
    repeat(6) { content.addView(panelText("占位内容 ${it + 1}：让页面足够长，定位才需要滚动。"), cardParams()) }
    content.addView(farTarget, cardParams())
}

private fun SampleActivity.buildNestedDragCard(palette: LumenPalette): LinearLayout {
    fun section(title: String, body: LinearLayout, initiallyExpanded: Boolean): LinearLayout {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = lumen.cardBackground(palette.surface, 12f)
        }
        val arrow = TextView(this).apply { text = "⌄"; setTextColor(palette.textPrimary); textSize = 20f }
        val header = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = CoverableRippleDrawable.rounded(palette, dp(12).toFloat())
            addView(TextView(context).apply { text = title; textSize = 14f; setTextColor(palette.textPrimary) },
                LinearLayout.LayoutParams(0, dp(48), 1f))
            addView(arrow)
        }
        card.addView(header, LinearLayout.LayoutParams(-1, -2))
        card.addView(body, LinearLayout.LayoutParams(-1, -2))
        val controller = SectionExpansionController(card, body, arrow, density,
            notifyPositionChanged = { lumen.notifyPositionChanged() }, recoil = true)
        nestedDragExpansions.add(controller)
        controller.setExpanded(initiallyExpanded, false)
        header.setOnClickListener { controller.setExpanded(!controller.expanded) }
        return card
    }
    val content = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(12), 0, dp(12), dp(12))
    }
    repeat(6) { index ->
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        repeat(8) { row ->
            body.addView(TextView(this).apply {
                text = "第 ${index + 1} 组 · 内容 ${row + 1}"
                textSize = 14f; setTextColor(palette.textSecondary)
                setPadding(dp(16), dp(12), dp(16), dp(12))
            }, LinearLayout.LayoutParams(-1, dp(48)))
        }
        content.addView(section("第二级 ${index + 1}：点按收起 / 展开，长按拖动", body, true),
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
    }
    return section("第一级：点按展开，长按向下拖动", content, false)
}

// ---------------- 页面 3：长按拖拽排序（lumen-controls） ----------------

internal fun SampleActivity.buildListPage(content: LinearLayout, palette: LumenPalette) {
    content.addView(caption("长按一行拾起，上下拖动排序；松手按拖动距离滑回落位（§12.5）。"))
    // 列表放行裁剪后，顶部/底部的阴影尾段要落进内边距，避免压到说明文字或状态行。
    val shadowOutset = LumenControlShadow.outsetPx(tuning.controlShadow, density)
    val verticalInset = maxOf(dp(16), shadowOutset)
    val items = MutableList(8) { "条目 ${it + 1}" }
    val adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = object : RecyclerView.ViewHolder(
            TextView(parent.context).apply {
                textSize = 16f
                setTextColor(palette.textPrimary)
                setPadding(dp(18), dp(14), dp(18), dp(14))
                background = lumen.cardBackground(palette.surface)
                layoutParams = RecyclerView.LayoutParams(-1, -2).apply { bottomMargin = dp(8) }
                // 列表行由 ItemTouchHelper 接管长按，不参与全局弹性。
                tag = ElasticInteractionController.EXCLUDED_TAG
            }
        ) {}

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            (holder.itemView as TextView).text = "≡  ${items[position]}"
        }

        override fun getItemCount() = items.size
    }
    val list = RecyclerView(this).apply {
        layoutManager = LinearLayoutManager(context)
        this.adapter = adapter
        isNestedScrollingEnabled = false
        // 排序只换顺序、条目数与行高都不变：声明尺寸固定后 notifyItemMoved 不再 requestLayout，
        // 整树重排与窗口级 OnGlobalLayout 都不会发生（它们会让悬浮栏白白重算一次可读性并重录）。
        setHasFixedSize(true)
        // 列表行背景带控件软阴影：RecyclerView 默认在自身边界裁掉子 View 之外的绘制（§5.6）。
        // 放行两层裁剪并留出内边距，行阴影才能完整画出，而不是在第一/最后一行和左右边缘被切一刀。
        clipChildren = false
        clipToPadding = false
        setPadding(dp(16), verticalInset, dp(16), verticalInset)
        // 行内状态自己渐变，不整行交叉淡化一下。
        (itemAnimator as? SimpleItemAnimator)?.supportsChangeAnimations = false
    }
    // 落库改文案不再整树重排：高度锁定后 setText 只重绘这一行（文案变长到需要更多行时会自动放回重排）。
    val status = panelText("顺序：${items.joinToString("、")}").apply { lockReadoutHeight() }
    val depth = ReorderDepthMotion().apply { onVisualMovement = { lumen.notifySurfaceTransformChanged(it) } }
    ItemTouchHelper(LumenReorderCallback(
        canDrag = { true },
        onMove = { from, to ->
            items.add(to, items.removeAt(from))
            adapter.notifyItemMoved(from, to)
            true
        },
        // 拖动中途不提交数据，松手后一次性落库。
        onDrop = { MicroMotion.swapText(status, "顺序：${items.joinToString("、")}") },
        motion = object : ReorderMotion {
            override fun onLift(view: View, targetScale: Float) = depth.lift(view, targetScale)
            override fun onDrop(view: View) = depth.drop(view)
        },
        // 行的位移与海拔缩放都不重录显示列表：逐帧通知，玻璃采样才跟着行走（§4）。
        onVisualMovement = { lumen.notifySurfaceTransformChanged(it) }
    )).attachToRecyclerView(list)
    content.addView(list, LinearLayout.LayoutParams(-1, -2))
    content.addView(status, cardParams())

    // §14.5 网格排序：GridLayoutManager 三列，方向自动放开到四向；大方块拾起时的放大量按尺寸封顶。
    content.addView(caption("三列网格：长按拾起后可上下左右换位。"))
    val tiles = MutableList(9) { "${it + 1}" }
    val gridAdapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = object : RecyclerView.ViewHolder(
            TextView(parent.context).apply {
                textSize = 20f
                gravity = Gravity.CENTER
                setTextColor(palette.textPrimary)
                background = lumen.cardBackground(palette.surface, 16f)
                layoutParams = RecyclerView.LayoutParams(-1, dp(96)).apply { setMargins(dp(4), dp(4), dp(4), dp(4)) }
                tag = ElasticInteractionController.EXCLUDED_TAG
            }
        ) {}

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            (holder.itemView as TextView).text = tiles[position]
        }

        override fun getItemCount() = tiles.size
    }
    val gridList = RecyclerView(this).apply {
        layoutManager = GridLayoutManager(context, 3)
        this.adapter = gridAdapter
        isNestedScrollingEnabled = false
        // 同纵向列表：方块数量与尺寸固定，排序只换位置。
        setHasFixedSize(true)
        // 同纵向列表：网格方块也有软阴影，父级不得在自身边界裁掉。
        clipChildren = false
        clipToPadding = false
        val gridInset = maxOf(dp(8), shadowOutset)
        setPadding(dp(8), gridInset, dp(8), gridInset)
        (itemAnimator as? SimpleItemAnimator)?.supportsChangeAnimations = false
    }
    ItemTouchHelper(LumenReorderCallback(
        canDrag = { true },
        onMove = { from, to ->
            tiles.add(to, tiles.removeAt(from))
            gridAdapter.notifyItemMoved(from, to)
            true
        },
        onDrop = {},
        motion = object : ReorderMotion {
            override fun onLift(view: View, targetScale: Float) = depth.lift(view, targetScale)
            override fun onDrop(view: View) = depth.drop(view)
        },
        onVisualMovement = { lumen.notifySurfaceTransformChanged(it) }
    )).attachToRecyclerView(gridList)
    content.addView(gridList, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) })
    content.addView(TextView(this).apply {
        text = "列表行的卡片表面同样是引擎材质。"
        textSize = 12f
        setTextColor(ColorUtils.setAlphaComponent(palette.textSecondary, 0xB0))
        setPadding(dp(6), 0, dp(6), dp(12))
    })
}

// ---------------- §13.11 选中框连贯滑动 ----------------

private fun SampleActivity.buildSlidingChoiceCard(palette: LumenPalette) = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL
    setPadding(dp(12), dp(14), dp(12), dp(12))
    background = lumen.cardBackground(palette.surface)
    clipChildren = false
    clipToPadding = false
    addView(TextView(context).apply {
        text = "选中框连贯滑动"
        textSize = 16f
        setTypeface(typeface, Typeface.BOLD)
        setTextColor(palette.textPrimary)
        setPadding(dp(6), 0, dp(6), dp(10))
    })
    val levels = listOf(
        "宽松" to "只拦截明确命中的内容。",
        "标准" to "推荐。明确命中与高度疑似都拦截。",
        "严格" to "疑似内容也拦截；可能误伤少量正常内容，说明文字更长，这一行会折成两行，选中框按实际高度伸缩。",
        "仅标记" to "不拦截，只在内容旁标注判定结果。"
    )
    val status = panelText("当前：标准")
    val titles = ArrayList<TextView>(levels.size)
    var choiceRef: LumenSlidingSelection? = null
    val choice = LumenSlidingSelection(
        context = context,
        indicatorBackground = lumen.selectionBackground(palette.surface, 14f),
        // 选中框自己滑动、下方内容不动：只按新原点重录，不把整窗切到稳定底图（§4）。
        notifyPositionChanged = { choiceRef?.let { lumen.notifySurfaceTransformChanged(it) } }
    )
    choiceRef = choice
    levels.forEach { (title, summary) ->
        val titleView = TextView(context).apply {
            text = title
            textSize = 16f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(palette.textSecondary)
        }
        titles += titleView
        choice.addOption(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(13), dp(16), dp(13))
            // 行只有涟漪：选中框在行下面滑动；长按拖动选中行时选中框跟着行形变。
            background = CoverableRippleDrawable.rounded(palette, dp(14).toFloat())
            addView(titleView)
            addView(TextView(context).apply {
                text = summary
                textSize = 12f
                setTextColor(palette.textSecondary)
                alpha = 0.72f
                setPadding(0, dp(4), 0, 0)
            })
        })
    }
    choice.setOnHighlightListener { index, weight ->
        titles[index].setTextColor(ColorUtils.blendARGB(palette.textSecondary, palette.primary, weight))
    }
    choice.select(1, animate = false)
    choice.onSelect = { index -> MicroMotion.swapText(status, "当前：${levels[index].first}") }
    addView(choice, LinearLayout.LayoutParams(-1, -2))
    addView(status)
}
