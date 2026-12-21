(() => {
  const reducedMotion = window.matchMedia?.("(prefers-reduced-motion: reduce)").matches ?? false;
  const hasObserver = "IntersectionObserver" in window;

  // Reveal sections only when the browser can animate them into view.
  const revealItems = [...document.querySelectorAll("[data-reveal]")];
  if (!reducedMotion && hasObserver && revealItems.length) {
    const revealObserver = new IntersectionObserver((entries, observer) => {
      entries.forEach((entry) => {
        if (!entry.isIntersecting) return;
        entry.target.classList.add("is-visible");
        observer.unobserve(entry.target);
      });
    }, { threshold: 0.12, rootMargin: "0px 0px -6% 0px" });
    revealItems.forEach((item) => revealObserver.observe(item));
    document.documentElement.classList.add("motion-ready");
  } else {
    revealItems.forEach((item) => item.classList.add("is-visible"));
  }

  // Keep the floating dock and progress line in sync with the page position.
  const dock = document.querySelector("[data-dock]");
  const progressFill = document.querySelector(".sf-progress > span");
  let scrollFrame = 0;
  const updateScroll = () => {
    scrollFrame = 0;
    const scrollable = document.documentElement.scrollHeight - window.innerHeight;
    const ratio = scrollable > 0 ? Math.min(1, Math.max(0, window.scrollY / scrollable)) : 0;
    document.documentElement.style.setProperty("--sf-progress", String(ratio));
    if (progressFill) progressFill.style.transform = `scaleX(${ratio})`;
    dock?.classList.toggle("is-scrolled", window.scrollY > 24);
  };
  window.addEventListener("scroll", () => {
    if (!scrollFrame) scrollFrame = window.requestAnimationFrame(updateScroll);
  }, { passive: true });
  updateScroll();

  // Highlight the dock link for the section currently in view.
  const navLinks = [...document.querySelectorAll("[data-nav][href^='#']")];
  const navSections = navLinks.flatMap((link) => {
    const section = document.querySelector(link.getAttribute("href"));
    return section ? [{ link, section }] : [];
  });
  const introSection = document.querySelector("#intro");
  if (introSection) navSections.unshift({ link: null, section: introSection });
  const syncActiveNav = () => {
    const markerY = Math.min(window.innerHeight * 0.32, 260);
    const currentSection = navSections.find(({ section }) => {
      const rect = section.getBoundingClientRect();
      return rect.top <= markerY && rect.bottom > markerY;
    })?.section;
    navSections.forEach(({ link, section }) => {
      if (!link) return;
      const active = section === currentSection;
      link.classList.toggle("is-active", active);
      if (active) link.setAttribute("aria-current", "location");
      else link.removeAttribute("aria-current");
    });
  };
  let navFrame = 0;
  const scheduleNavSync = () => {
    if (navFrame) return;
    navFrame = window.requestAnimationFrame(() => {
      navFrame = 0;
      syncActiveNav();
    });
  };
  window.addEventListener("scroll", scheduleNavSync, { passive: true });
  window.addEventListener("resize", scheduleNavSync, { passive: true });
  syncActiveNav();

  // Animate numeric facts once, without changing their meaning or suffix.
  const counters = [...document.querySelectorAll("[data-count]")];
  const animateCount = (item) => {
    const target = Number(item.dataset.count);
    if (!Number.isFinite(target)) return;
    const suffix = item.dataset.suffix ?? "";
    if (reducedMotion) {
      item.textContent = `${target}${suffix}`;
      return;
    }
    const duration = 820;
    let startTime;
    const tick = (time) => {
      startTime ??= time;
      const t = Math.min(1, (time - startTime) / duration);
      const eased = 1 - (1 - t) ** 3;
      item.textContent = `${Math.round(target * eased)}${suffix}`;
      if (t < 1) window.requestAnimationFrame(tick);
    };
    window.requestAnimationFrame(tick);
  };
  if (hasObserver) {
    const counterObserver = new IntersectionObserver((entries, observer) => {
      entries.forEach((entry) => {
        if (!entry.isIntersecting) return;
        animateCount(entry.target);
        observer.unobserve(entry.target);
      });
    }, { threshold: 0.6 });
    counters.forEach((item) => counterObserver.observe(item));
  }

  // Implement the standard roving-tabindex pattern for all interactive tab sets.
  const tablists = [...document.querySelectorAll('[role="tablist"]')];
  tablists.forEach((tablist) => {
    const tabs = [...tablist.querySelectorAll('[role="tab"]')]
      .filter((tab) => tab.closest('[role="tablist"]') === tablist);
    if (!tabs.length) return;

    const panelIds = [...new Set(tabs.flatMap((tab) =>
      (tab.getAttribute("aria-controls") || "").split(/\s+/).filter(Boolean)))];
    const sharedPanelIds = new Set(panelIds.filter((id) =>
      tabs.filter((tab) => (tab.getAttribute("aria-controls") || "").split(/\s+/).includes(id)).length > 1));
    const selectTab = (selectedTab) => {
      tabs.forEach((tab) => {
        const selected = tab === selectedTab;
        tab.setAttribute("aria-selected", String(selected));
        tab.tabIndex = selected ? 0 : -1;
      });
      const selectedPanelIds = new Set((selectedTab.getAttribute("aria-controls") || "").split(/\s+/).filter(Boolean));
      panelIds.forEach((id) => {
        const panel = document.getElementById(id);
        if (!panel || panel.getAttribute("role") !== "tabpanel") return;
        const selected = selectedPanelIds.has(id);
        panel.setAttribute("aria-hidden", String(!selected));
        if (!sharedPanelIds.has(id)) {
          if (selected) panel.removeAttribute("hidden");
          else panel.setAttribute("hidden", "");
        }
        if (selected) panel.setAttribute("aria-labelledby", selectedTab.id);
      });
    };

    const initiallySelected = tabs.find((tab) => tab.getAttribute("aria-selected") === "true") || tabs[0];
    selectTab(initiallySelected);
    tablist.addEventListener("click", (event) => {
      const target = event.target instanceof Element ? event.target.closest('[role="tab"]') : null;
      if (target && tabs.includes(target)) selectTab(target);
    });
    tablist.addEventListener("keydown", (event) => {
      const target = event.target instanceof Element ? event.target.closest('[role="tab"]') : null;
      const current = tabs.indexOf(target);
      if (current < 0) return;
      const vertical = tablist.getAttribute("aria-orientation") === "vertical";
      const rtl = !vertical && getComputedStyle(tablist).direction === "rtl";
      let next = current;
      if (event.key === "Home") next = 0;
      else if (event.key === "End") next = tabs.length - 1;
      else if ((vertical && event.key === "ArrowDown") || (!vertical && event.key === (rtl ? "ArrowLeft" : "ArrowRight"))) {
        next = (current + 1) % tabs.length;
      } else if ((vertical && event.key === "ArrowUp") || (!vertical && event.key === (rtl ? "ArrowRight" : "ArrowLeft"))) {
        next = (current - 1 + tabs.length) % tabs.length;
      } else return;
      event.preventDefault();
      tabs[next].focus();
      tabs[next].click();
    });
  });

  // Pointer effects are decorative and are disabled for reduced motion / touch.
  const finePointer = window.matchMedia?.("(hover: hover) and (pointer: fine)").matches ?? false;
  if (!reducedMotion && finePointer) {
    document.querySelectorAll("[data-tilt]").forEach((item) => {
      item.addEventListener("pointermove", (event) => {
        const rect = item.getBoundingClientRect();
        if (!rect.width || !rect.height) return;
        const x = (event.clientX - rect.left) / rect.width - 0.5;
        const y = (event.clientY - rect.top) / rect.height - 0.5;
        item.style.setProperty("--rx", `${(-y * 7).toFixed(2)}deg`);
        item.style.setProperty("--ry", `${(x * 7).toFixed(2)}deg`);
      });
      item.addEventListener("pointerleave", () => {
        item.style.setProperty("--rx", "0deg");
        item.style.setProperty("--ry", "0deg");
      });
    });

    document.querySelectorAll("[data-spotlight]").forEach((item) => {
      item.addEventListener("pointermove", (event) => {
        const rect = item.getBoundingClientRect();
        if (!rect.width || !rect.height) return;
        item.style.setProperty("--mx", `${((event.clientX - rect.left) / rect.width) * 100}%`);
        item.style.setProperty("--my", `${((event.clientY - rect.top) / rect.height) * 100}%`);
      });
    });

    document.querySelectorAll("[data-magnetic]").forEach((item) => {
      item.addEventListener("pointermove", (event) => {
        const rect = item.getBoundingClientRect();
        if (!rect.width || !rect.height) return;
        const x = (event.clientX - rect.left) / rect.width - 0.5;
        const y = (event.clientY - rect.top) / rect.height - 0.5;
        item.style.setProperty("--mg-x", `${(x * 10).toFixed(1)}px`);
        item.style.setProperty("--mg-y", `${(y * 10).toFixed(1)}px`);
      });
      item.addEventListener("pointerleave", () => {
        item.style.setProperty("--mg-x", "0px");
        item.style.setProperty("--mg-y", "0px");
      });
    });
  }

  // Interactive rule-engine demo, with an explicit safe outcome for drama.
  const scenarioData = {
    ad: {
      node: "pkg: com.phoenix.read · 浮层包含「广告」「点击了解详情」",
      rule: "命中规则：feed_ad_swipe（文本 + 控件特征）",
      guard: "包名✓ · 无正剧控件✓ · 无倒计时✓ · 限流通过✓",
      action: "上滑跳过",
      log: "记录已写入本机日志，等待下一帧确认",
      blocked: false
    },
    next: {
      node: "pkg: com.phoenix.read · 识别到「继续观看」「下一集」片尾提示",
      rule: "命中规则：episode_end_continue（片尾提示）",
      guard: "包名✓ · 续播提示明确✓ · 动作频率允许✓",
      action: "上滑续播",
      log: "片尾命中续播规则，已进入下一集",
      blocked: false
    },
    drama: {
      node: "pkg: com.phoenix.read · 播放控件可见 · 当前为第 12 集",
      rule: "广告候选被正剧保护规则拦截",
      guard: "正剧控件命中 · 广告动作禁止",
      action: "保持不动",
      log: "安全护栏生效：当前内容未被打断",
      blocked: true
    }
  };
  const scenarioButtons = [...document.querySelectorAll("[data-scenario-btn]")];
  const pipeline = document.querySelector("[data-sim-stage]");
  const replayButton = document.querySelector("[data-sim-replay]");
  const demoFields = {
    node: document.querySelector("[data-sim-node]"),
    rule: document.querySelector("[data-sim-rule]"),
    guard: document.querySelector("[data-sim-guard]"),
    action: document.querySelector("[data-sim-action]"),
    log: document.querySelector("[data-sim-log]")
  };
  const demoSteps = pipeline ? [...pipeline.querySelectorAll("[data-sim-step]")] : [];
  const demoWires = pipeline ? [...pipeline.querySelectorAll(".sf-pipe-wire")] : [];
  let demoTimers = [];
  let selectedScenario = "ad";
  let demoHasStarted = false;
  const clearDemoTimers = () => {
    demoTimers.forEach(window.clearTimeout);
    demoTimers = [];
  };
  const runDemo = (scenario = selectedScenario) => {
    const data = scenarioData[scenario];
    if (!data || !pipeline) return;
    selectedScenario = scenario;
    demoHasStarted = true;
    pipeline.dataset.simStage = scenario;
    clearDemoTimers();
    Object.entries(demoFields).forEach(([key, element]) => {
      if (element) element.textContent = data[key];
    });
    demoSteps.forEach((step) => step.classList.remove("is-running", "is-done", "is-blocked"));
    demoWires.forEach((wire) => wire.classList.remove("is-live"));

    if (reducedMotion) {
      demoSteps.forEach((step, index) => {
        step.classList.add(data.blocked && index === demoSteps.length - 1 ? "is-blocked" : "is-done");
      });
      demoWires.forEach((wire) => wire.classList.add("is-live"));
      return;
    }

    demoSteps.forEach((step, index) => {
      const delay = index * 570;
      demoTimers.push(window.setTimeout(() => {
        step.classList.add("is-running");
        if (index > 0) demoWires[index - 1]?.classList.add("is-live");
      }, delay));
      demoTimers.push(window.setTimeout(() => {
        step.classList.remove("is-running");
        step.classList.add(data.blocked && index === demoSteps.length - 1 ? "is-blocked" : "is-done");
      }, delay + 420));
    });
  };
  scenarioButtons.forEach((button) => {
    button.addEventListener("click", () => {
      scenarioButtons.forEach((candidate) => {
        const active = candidate === button;
        candidate.classList.toggle("is-active", active);
        candidate.setAttribute("aria-selected", String(active));
      });
      runDemo(button.dataset.scenarioBtn);
    });
  });
  replayButton?.addEventListener("click", () => runDemo());
  if (pipeline && hasObserver) {
    const demoObserver = new IntersectionObserver(([entry], observer) => {
      if (!entry.isIntersecting || demoHasStarted) return;
      observer.unobserve(pipeline);
      runDemo(pipeline.dataset.simStage || "ad");
    }, { threshold: 0.2 });
    demoObserver.observe(pipeline);
  } else if (pipeline) {
    runDemo(pipeline.dataset.simStage || "ad");
  }

  // Real-device screenshot tabs.
  const shotTabs = [...document.querySelectorAll("[data-shot-tab]")];
  const shotPanels = [...document.querySelectorAll("[data-shot-panel]")];
  const activateShot = (index) => {
    shotTabs.forEach((tab) => {
      const active = tab.dataset.shotTab === index;
      tab.classList.toggle("is-active", active);
      tab.setAttribute("aria-selected", String(active));
    });
    shotPanels.forEach((panel) => {
      const active = panel.dataset.shotPanel === index;
      panel.classList.toggle("is-active", active);
      panel.setAttribute("aria-hidden", String(!active));
      if (active) panel.removeAttribute("hidden");
      else panel.setAttribute("hidden", "");
    });
  };
  shotTabs.forEach((tab) => tab.addEventListener("click", () => activateShot(tab.dataset.shotTab)));
  if (shotTabs.length) activateShot(shotTabs.find((tab) => tab.classList.contains("is-active"))?.dataset.shotTab ?? "0");

  // Safety guard selector and its live explanation.
  const guardCopy = [
    ["包名闸门", "仅当前台应用属于已订阅的规则包名时，引擎才会进入判定流程；切回系统桌面、聊天或支付应用时自动静默。"],
    ["超大目标不点", "面积达到屏幕 60% 的可点节点通常是整页容器，不会被点击，避免误入广告落地页。"],
    ["正剧保护", "页面出现播放控件或集数文案时，广告动作一律不执行，优先保护正在观看的内容。"],
    ["倒计时等待", "检测到「3 秒」等倒计时窗口时先不动作，避免干扰倒计时中的页面。"],
    ["横屏只点不划", "横屏读不到足够文字时，不执行上滑；只保留明确的小按钮点击规则。"],
    ["动作限流", "每个订阅限制短时动作次数，超过频率后暂停，避免连续手势。"],
    ["未知页面不动", "没有规则命中就不执行任何手势；规则包不能要求引擎猜测页面意图。"]
  ];
  const guardButtons = [...document.querySelectorAll("[data-guard-btn]")];
  const guardDetail = document.querySelector("[data-guard-detail]");
  const guardTitle = document.querySelector("[data-guard-title]");
  const guardDesc = document.querySelector("[data-guard-desc]");
  let guardSwapFrame = 0;
  let guardSwapTimer = 0;
  guardButtons.forEach((button) => {
    button.addEventListener("click", () => {
      guardButtons.forEach((candidate) => {
        const active = candidate === button;
        candidate.classList.toggle("is-active", active);
        candidate.setAttribute("aria-selected", String(active));
      });
      const copy = guardCopy[Number(button.dataset.guardBtn)];
      if (copy && guardTitle && guardDesc) {
        guardTitle.textContent = copy[0];
        guardDesc.textContent = copy[1];
        if (guardDetail && !reducedMotion) {
          guardDetail.classList.remove("is-swap");
          window.cancelAnimationFrame(guardSwapFrame);
          window.clearTimeout(guardSwapTimer);
          guardSwapFrame = window.requestAnimationFrame(() => {
            guardDetail.classList.add("is-swap");
            guardSwapTimer = window.setTimeout(() => guardDetail.classList.remove("is-swap"), 500);
          });
        }
      }
    });
  });

  // Keep the FAQ native and usable, with one answer open at a time.
  document.querySelectorAll(".sf-faq-list details").forEach((detail) => {
    detail.addEventListener("toggle", () => {
      if (!detail.open) return;
      detail.parentElement.querySelectorAll("details[open]").forEach((other) => {
        if (other !== detail) other.open = false;
      });
    });
  });

  // Low-density starfield, paused outside the viewport or in a hidden tab.
  const canvas = document.querySelector("canvas#sf-stars[data-fx='starfield']");
  const context = !reducedMotion && canvas?.getContext ? canvas.getContext("2d", { alpha: true }) : null;
  if (!canvas || !context) return;
  const stars = [];
  let canvasWidth = 0;
  let canvasHeight = 0;
  let canvasDpr = 0;
  let canvasVisible = false;
  let frame = 0;

  const resizeStars = () => {
    const rect = canvas.getBoundingClientRect();
    const dpr = Math.min(window.devicePixelRatio || 1, 1.5);
    const nextWidth = Math.max(1, rect.width);
    const nextHeight = Math.max(1, rect.height);
    if (Math.abs(nextWidth - canvasWidth) < 1 && Math.abs(nextHeight - canvasHeight) < 1 && dpr === canvasDpr) return;
    const scaleX = canvasWidth > 0 ? nextWidth / canvasWidth : 1;
    const scaleY = canvasHeight > 0 ? nextHeight / canvasHeight : 1;
    canvasWidth = nextWidth;
    canvasHeight = nextHeight;
    canvasDpr = dpr;
    canvas.width = Math.round(canvasWidth * dpr);
    canvas.height = Math.round(canvasHeight * dpr);
    context.setTransform(dpr, 0, 0, dpr, 0, 0);
    const count = Math.min(38, Math.max(18, Math.round((canvasWidth * canvasHeight) / 42000)));
    stars.forEach((star) => {
      star.x = Math.min(canvasWidth, Math.max(0, star.x * scaleX));
      star.y = Math.min(canvasHeight, Math.max(0, star.y * scaleY));
    });
    stars.length = Math.min(stars.length, count);
    while (stars.length < count) {
      stars.push({
        x: Math.random() * canvasWidth,
        y: Math.random() * canvasHeight,
        vx: (Math.random() - 0.5) * 0.13,
        vy: (Math.random() - 0.5) * 0.13,
        radius: Math.random() * 1.15 + 0.35,
        alpha: Math.random() * 0.34 + 0.16
      });
    }
  };

  const paintStars = () => {
    frame = 0;
    if (!canvasVisible || document.hidden) return;
    context.clearRect(0, 0, canvasWidth, canvasHeight);
    stars.forEach((star, index) => {
      star.x += star.vx;
      star.y += star.vy;
      if (star.x < 0 || star.x > canvasWidth) star.vx *= -1;
      if (star.y < 0 || star.y > canvasHeight) star.vy *= -1;
      context.beginPath();
      context.arc(star.x, star.y, star.radius, 0, Math.PI * 2);
      context.fillStyle = `rgba(150, 210, 255, ${star.alpha})`;
      context.fill();
      for (let j = index + 1; j < stars.length; j += 1) {
        const other = stars[j];
        const distance = Math.hypot(star.x - other.x, star.y - other.y);
        if (distance > 135) continue;
        context.beginPath();
        context.moveTo(star.x, star.y);
        context.lineTo(other.x, other.y);
        context.strokeStyle = `rgba(90, 190, 255, ${(1 - distance / 135) * 0.12})`;
        context.stroke();
      }
    });
    frame = window.requestAnimationFrame(paintStars);
  };
  const startStars = () => {
    if (canvasVisible && !document.hidden && !frame) frame = window.requestAnimationFrame(paintStars);
  };
  const stopStars = () => {
    if (frame) window.cancelAnimationFrame(frame);
    frame = 0;
  };

  resizeStars();
  window.addEventListener("resize", resizeStars, { passive: true });
  document.addEventListener("visibilitychange", () => document.hidden ? stopStars() : startStars());
  if (hasObserver) {
    const canvasObserver = new IntersectionObserver(([entry]) => {
      canvasVisible = entry.isIntersecting;
      canvasVisible ? startStars() : stopStars();
    });
    canvasObserver.observe(canvas);
  } else {
    canvasVisible = true;
    startStars();
  }
})();
