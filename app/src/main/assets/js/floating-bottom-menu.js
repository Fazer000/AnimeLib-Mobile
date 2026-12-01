(function() {
    'use strict';

    var STYLE_ID = 'animelib-m3-floating-bottom-menu-style';
    var HIDE_STYLE_ID = 'bs-hide-bottom-menu-style';
    var ROOT_ATTR = 'data-al-floating-nav';
    var lastAppliedVars = {};

    function isIgnoredDomain() {
        try {
            var host = (window.location && window.location.hostname) ? window.location.hostname.toLowerCase() : '';
            var href = (window.location && window.location.href) ? window.location.href.toLowerCase() : '';
            if (host === 'auth.hentaicdn.org' ||
                host.indexOf('auth.hentaicdn.org') !== -1 ||
                href.indexOf('auth.hentaicdn.org') !== -1 ||
                href.indexOf('hentaicdn.org/auth') !== -1) {
                return true;
            }
        } catch (e) {}
        return false;
    }

    function isBottomSheetHidden() {
        return !!document.getElementById(HIDE_STYLE_ID);
    }

    function teardownStyle() {
        var el = document.getElementById(STYLE_ID);
        if (el) el.remove();
        if (document.documentElement) {
            document.documentElement.removeAttribute(ROOT_ATTR);
        }
    }

    function clampByte(v) {
        return Math.max(0, Math.min(255, Math.round(v)));
    }

    function parseRgbColor(raw) {
        if (!raw) return null;
        var str = String(raw).trim();
        if (!str || str === 'transparent' || str === 'none' || str === 'inherit' || str === 'initial') {
            return null;
        }

        // Raw "r, g, b" or "r g b" triplet (e.g. --background-elevated-1-rgb)
        var triplet = str.match(/^(\d{1,3})\s*[,\s]\s*(\d{1,3})\s*[,\s]\s*(\d{1,3})$/);
        if (triplet) {
            return {
                r: clampByte(parseInt(triplet[1], 10)),
                g: clampByte(parseInt(triplet[2], 10)),
                b: clampByte(parseInt(triplet[3], 10)),
                a: 1
            };
        }

        // Hex (#rgb, #rgba, #rrggbb, #rrggbbaa)
        var hex = str.match(/^#([0-9a-f]{3,8})$/i);
        if (hex) {
            var h = hex[1];
            if (h.length === 3 || h.length === 4) {
                var r3 = parseInt(h[0] + h[0], 16);
                var g3 = parseInt(h[1] + h[1], 16);
                var b3 = parseInt(h[2] + h[2], 16);
                var a3 = h.length === 4 ? parseInt(h[3] + h[3], 16) / 255 : 1;
                return a3 > 0.01 ? { r: r3, g: g3, b: b3, a: a3 } : null;
            }
            if (h.length === 6 || h.length === 8) {
                var r6 = parseInt(h.slice(0, 2), 16);
                var g6 = parseInt(h.slice(2, 4), 16);
                var b6 = parseInt(h.slice(4, 6), 16);
                var a6 = h.length === 8 ? parseInt(h.slice(6, 8), 16) / 255 : 1;
                return a6 > 0.01 ? { r: r6, g: g6, b: b6, a: a6 } : null;
            }
        }

        // rgb() / rgba()
        var rgb = str.match(/^rgba?\(\s*([\d.]+)\s*[,\s]\s*([\d.]+)\s*[,\s]\s*([\d.]+)(?:\s*[,/]\s*([\d.]+%?))?\s*\)$/i);
        if (rgb) {
            var alpha = 1;
            if (rgb[4] !== undefined) {
                alpha = rgb[4].indexOf('%') !== -1
                    ? parseFloat(rgb[4]) / 100
                    : parseFloat(rgb[4]);
            }
            if (isNaN(alpha) || alpha <= 0.01) return null;
            return {
                r: clampByte(parseFloat(rgb[1])),
                g: clampByte(parseFloat(rgb[2])),
                b: clampByte(parseFloat(rgb[3])),
                a: alpha
            };
        }

        // Browser CSS color resolver fallback (hsl, oklch, named colors, color-mix, etc.)
        try {
            if (document.body) {
                var probe = document.createElement('span');
                probe.style.display = 'none';
                probe.style.color = str;
                document.body.appendChild(probe);
                var resolved = window.getComputedStyle(probe).color;
                probe.remove();
                if (resolved && resolved !== str) {
                    return parseRgbColor(resolved);
                }
            }
        } catch (e) {}

        return null;
    }

    function luminance(c) {
        return 0.299 * c.r + 0.587 * c.g + 0.114 * c.b;
    }

    function saturation(c) {
        return Math.max(c.r, c.g, c.b) - Math.min(c.r, c.g, c.b);
    }

    function mixColor(c1, c2, ratio) {
        var t = Math.max(0, Math.min(1, ratio));
        return {
            r: clampByte(c1.r + (c2.r - c1.r) * t),
            g: clampByte(c1.g + (c2.g - c1.g) * t),
            b: clampByte(c1.b + (c2.b - c1.b) * t),
            a: 1
        };
    }

    function readCssVar(style, names) {
        if (!style) return null;
        for (var i = 0; i < names.length; i++) {
            var val = style.getPropertyValue(names[i]);
            if (val && val.trim()) {
                var parsed = parseRgbColor(val.trim());
                if (parsed) return parsed;
            }
        }
        return null;
    }

    function detectDarkTheme(docEl, bgColor) {
        if (bgColor) {
            return luminance(bgColor) < 128;
        }
        var themeAttr = docEl ? docEl.getAttribute('data-theme') : '';
        if (themeAttr === 'dark') return true;
        if (themeAttr === 'light') return false;
        return !!(window.matchMedia && window.matchMedia('(prefers-color-scheme: dark)').matches);
    }

    function resolveAccentColor(rootStyle, isDark) {
        // 1. Site's own primary/brand CSS variables (adapts per Lib site & theme)
        var primaryVarNames = [
            '--primary',
            '--primary-rgb',
            '--color-primary',
            '--color-primary-rgb',
            '--primary-color',
            '--primary-base',
            '--primary-500',
            '--primary-darken',
            '--btn-primary-bg',
            '--brand-primary',
            '--brand-color',
            '--accent',
            '--accent-color',
            '--link-color'
        ];
        var candidate = readCssVar(rootStyle, primaryVarNames);
        if (candidate && saturation(candidate) >= 18) {
            return candidate;
        }

        // 2. External primary button rendered by the site
        try {
            var primaryBtn = document.querySelector('.btn.variant-primary, button.variant-primary, a.variant-primary');
            if (primaryBtn) {
                var btnBg = parseRgbColor(window.getComputedStyle(primaryBtn).backgroundColor);
                if (btnBg && saturation(btnBg) >= 24) {
                    return btnBg;
                }
            }
        } catch (e) {}

        // 3. Chromatic site header color (e.g. MangaLib orange, RanobeLib blue in light mode)
        var headerColor = readCssVar(rootStyle, ['--header-color-rgb', '--header-color', '--header-bg']);
        if (headerColor && saturation(headerColor) >= 35) {
            return headerColor;
        }

        // 4. Site focus ring color (e.g. AnimeLib purple)
        var focusColor = readCssVar(rootStyle, ['--input-border-focus']);
        if (focusColor && saturation(focusColor) >= 18) {
            return focusColor;
        }

        // 5. Host-aware fallback if stylesheet variables haven't resolved yet
        var host = (window.location && window.location.hostname) ? window.location.hostname.toLowerCase() : '';
        if (host.indexOf('manga') !== -1) return { r: 242, g: 140, b: 40, a: 1 };
        if (host.indexOf('ranobe') !== -1) return { r: 59, g: 130, b: 246, a: 1 };
        if (host.indexOf('hentai') !== -1) return { r: 236, g: 72, b: 153, a: 1 };
        return isDark ? { r: 158, g: 112, b: 238, a: 1 } : { r: 136, g: 82, b: 222, a: 1 };
    }

    function setRootVarIfChanged(docEl, name, value) {
        if (lastAppliedVars[name] === value) return;
        lastAppliedVars[name] = value;
        docEl.style.setProperty(name, value);
    }

    function syncThemeVars() {
        if (isIgnoredDomain() || isBottomSheetHidden()) {
            teardownStyle();
            return;
        }

        var docEl = document.documentElement;
        if (!docEl) return;

        var rootStyle = null;
        var bodyStyle = null;
        try {
            rootStyle = window.getComputedStyle(docEl);
            if (document.body) {
                bodyStyle = window.getComputedStyle(document.body);
            }
        } catch (e) {}

        var pageBg = readCssVar(rootStyle, ['--background-rgb', '--background']) ||
            (bodyStyle ? parseRgbColor(bodyStyle.backgroundColor) : null);

        var isDark = detectDarkTheme(docEl, pageBg);

        // Elevated surface strictly from site variables
        var surface = readCssVar(rootStyle, [
            '--background-elevated-1-rgb',
            '--background-elevated-1',
            '--background-elevated-2-rgb',
            '--background-elevated-2',
            '--foreground-rgb',
            '--foreground',
            '--background-dark'
        ]) || (isDark ? { r: 28, g: 28, b: 30, a: 1 } : { r: 255, g: 255, b: 255, a: 1 });

        // Guarantee subtle M3 tonal separation if site's elevated surface equals page background
        if (pageBg && Math.abs(luminance(surface) - luminance(pageBg)) < 8) {
            surface = isDark
                ? mixColor(surface, { r: 255, g: 255, b: 255 }, 0.08)
                : mixColor(surface, { r: 255, g: 255, b: 255 }, 0.85);
        }

        var accent = resolveAccentColor(rootStyle, isDark);

        // Ensure crisp foreground contrast for active icon inside the tonal pill
        var activeFg = accent;
        var accentLum = luminance(accent);
        if (isDark && accentLum < 105) {
            activeFg = mixColor(accent, { r: 255, g: 255, b: 255 }, 0.30);
        } else if (!isDark && accentLum > 185) {
            activeFg = mixColor(accent, { r: 0, g: 0, b: 0 }, 0.25);
        }

        // Inactive icon color derived from site text tokens
        var textPrimary = readCssVar(rootStyle, ['--text-primary', '--text-color']) ||
            (bodyStyle ? parseRgbColor(bodyStyle.color) : null) ||
            (isDark ? { r: 235, g: 235, b: 240, a: 1 } : { r: 28, g: 28, b: 32, a: 1 });
        var textSecondary = readCssVar(rootStyle, ['--text-secondary', '--text-muted']);

        var inactiveFgCss = textSecondary
            ? 'rgba(' + textSecondary.r + ', ' + textSecondary.g + ', ' + textSecondary.b + ', ' + (isDark ? '0.88' : '0.84') + ')'
            : 'rgba(' + textPrimary.r + ', ' + textPrimary.g + ', ' + textPrimary.b + ', ' + (isDark ? '0.68' : '0.64') + ')';

        // Hairline border derived from site border tokens
        var borderParsed = readCssVar(rootStyle, ['--border-darker', '--border-base', '--border-opacity', '--border-light']);
        var borderCss;
        if (borderParsed) {
            borderCss = isDark
                ? 'rgba(' + Math.min(255, borderParsed.r + 36) + ', ' + Math.min(255, borderParsed.g + 36) + ', ' + Math.min(255, borderParsed.b + 40) + ', 0.42)'
                : 'rgba(' + borderParsed.r + ', ' + borderParsed.g + ', ' + borderParsed.b + ', 0.52)';
        } else {
            borderCss = isDark ? 'rgba(255, 255, 255, 0.11)' : 'rgba(15, 23, 42, 0.09)';
        }

        // Subtle M3 tonal surface tint matching site accent
        var tintedSurface = mixColor(surface, accent, isDark ? 0.04 : 0.025);
        var navBgCss = 'rgba(' + tintedSurface.r + ', ' + tintedSurface.g + ', ' + tintedSurface.b + ', ' + (isDark ? '0.88' : '0.92') + ')';

        var indicatorBgCss = 'rgba(' + accent.r + ', ' + accent.g + ', ' + accent.b + ', ' + (isDark ? '0.22' : '0.14') + ')';
        var indicatorBorderCss = 'rgba(' + accent.r + ', ' + accent.g + ', ' + accent.b + ', ' + (isDark ? '0.28' : '0.18') + ')';
        var pressBgCss = 'rgba(' + accent.r + ', ' + accent.g + ', ' + accent.b + ', ' + (isDark ? '0.13' : '0.09') + ')';

        var shadowCss = isDark
            ? '0 10px 30px rgba(0, 0, 0, 0.52), 0 3px 10px rgba(0, 0, 0, 0.34), inset 0 1px 0 rgba(255, 255, 255, 0.08)'
            : '0 10px 28px rgba(15, 23, 42, 0.13), 0 2px 8px rgba(15, 23, 42, 0.07), inset 0 1px 0 rgba(255, 255, 255, 0.92)';

        setRootVarIfChanged(docEl, '--al-m3-nav-bg', navBgCss);
        setRootVarIfChanged(docEl, '--al-m3-nav-border', borderCss);
        setRootVarIfChanged(docEl, '--al-m3-nav-shadow', shadowCss);
        setRootVarIfChanged(docEl, '--al-m3-nav-indicator', indicatorBgCss);
        setRootVarIfChanged(docEl, '--al-m3-nav-indicator-border', indicatorBorderCss);
        setRootVarIfChanged(docEl, '--al-m3-nav-press-bg', pressBgCss);
        setRootVarIfChanged(docEl, '--al-m3-nav-active-fg', 'rgb(' + activeFg.r + ', ' + activeFg.g + ', ' + activeFg.b + ')');
        setRootVarIfChanged(docEl, '--al-m3-nav-inactive-fg', inactiveFgCss);
    }

    function buildCss() {
        var g = 'html[' + ROOT_ATTR + '="1"]';
        return [
            /* Pure visual M3 floating capsule shell — preserves site's own display, grid layout, areas & responsive visibility */
            g + ' [data-mobile-bottom-menu] {',
            '    left: 0 !important;',
            '    right: 0 !important;',
            '    inset-inline: 0 !important;',
            '    bottom: calc(9px + env(safe-area-inset-bottom, 0px)) !important;',
            '    top: auto !important;',
            '    width: calc(100% - 20px) !important;',
            '    min-width: 0 !important;',
            '    max-width: min(480px, calc(100% - 20px)) !important;',
            '    height: auto !important;',
            '    min-height: 62px !important;',
            '    margin-left: auto !important;',
            '    margin-right: auto !important;',
            '    margin-top: 0 !important;',
            '    margin-bottom: 0 !important;',
            '    padding: 6px 12px !important;',
            '    box-sizing: border-box !important;',
            '    border-radius: 28px !important;',
            '    background: var(--al-m3-nav-bg, var(--background-elevated-1, var(--foreground))) !important;',
            '    border: 1px solid var(--al-m3-nav-border, var(--border-base, rgba(128, 128, 128, 0.22))) !important;',
            '    box-shadow: var(--al-m3-nav-shadow, 0 8px 26px rgba(0, 0, 0, 0.28)) !important;',
            '    backdrop-filter: blur(22px) saturate(165%) !important;',
            '    -webkit-backdrop-filter: blur(22px) saturate(165%) !important;',
            '    overflow: hidden !important;',
            '    isolation: isolate !important;',
            '    transition: transform 280ms cubic-bezier(0.2, 0, 0, 1), opacity 220ms ease, background-color 240ms ease, border-color 240ms ease, box-shadow 240ms ease !important;',
            '}',

            /* Slide completely off-screen when site unpins/hides bottom menu on scroll */
            g + ' body.head-track_unpinned [data-mobile-bottom-menu],',
            g + ' .head-track_unpinned [data-mobile-bottom-menu],',
            g + ' [data-mobile-bottom-menu].is-hidden,',
            g + ' [data-mobile-bottom-menu].is-hide,',
            g + ' [data-mobile-bottom-menu][data-hidden="true"] {',
            '    transform: translateY(calc(100% + 28px)) !important;',
            '    opacity: 0 !important;',
            '    pointer-events: none !important;',
            '}',

            /* Pure visual styling on menu items (layout/display/sizing stays 100% controlled by the site) */
            g + ' [data-mobile-bottom-menu] > [data-bottom-menu-name] {',
            '    position: relative !important;',
            '    border-radius: 22px !important;',
            '    background: transparent !important;',
            '    box-shadow: none !important;',
            '    color: var(--al-m3-nav-inactive-fg, var(--text-secondary, currentColor)) !important;',
            '    -webkit-tap-highlight-color: transparent !important;',
            '    transition: color 200ms ease !important;',
            '}',

            /* Decorative M3 tonal pill behind active/pressed item with generous inner breathing room */
            g + ' [data-mobile-bottom-menu] > [data-bottom-menu-name]::before {',
            '    content: "" !important;',
            '    position: absolute !important;',
            '    top: 50% !important;',
            '    left: 50% !important;',
            '    min-width: 60px !important;',
            '    width: min(66px, calc(100% - 2px)) !important;',
            '    height: 46px !important;',
            '    border-radius: 999px !important;',
            '    background: transparent !important;',
            '    border: 1px solid transparent !important;',
            '    transform: translate(-50%, -50%) scale(0.76) !important;',
            '    opacity: 0 !important;',
            '    pointer-events: none !important;',
            '    z-index: 0 !important;',
            '    transition: transform 260ms cubic-bezier(0.2, 0.9, 0.25, 1.15), opacity 200ms ease, background-color 200ms ease, border-color 200ms ease !important;',
            '}',

            /* Keep item content above the decorative pill without altering its layout */
            g + ' [data-mobile-bottom-menu] > [data-bottom-menu-name] > * {',
            '    position: relative !important;',
            '    z-index: 1 !important;',
            '    transition: transform 160ms cubic-bezier(0.2, 0.8, 0.2, 1), color 200ms ease !important;',
            '}',

            g + ' [data-mobile-bottom-menu] > [data-bottom-menu-name] > a,',
            g + ' [data-mobile-bottom-menu] > [data-bottom-menu-name] > div,',
            g + ' [data-mobile-bottom-menu] > [data-bottom-menu-name] > button {',
            '    background: transparent !important;',
            '    box-shadow: none !important;',
            '    color: inherit !important;',
            '    -webkit-tap-highlight-color: transparent !important;',
            '}',

            /* Tactile M3 press feedback */
            g + ' [data-mobile-bottom-menu] > [data-bottom-menu-name]:active::before {',
            '    background: var(--al-m3-nav-press-bg) !important;',
            '    transform: translate(-50%, -50%) scale(0.94) !important;',
            '    opacity: 1 !important;',
            '}',

            g + ' [data-mobile-bottom-menu] > [data-bottom-menu-name]:active > * {',
            '    transform: scale(0.90) !important;',
            '}',

            /* Pure CSS active state for direct items & wrapper items (avoids prefix false-positive on home) */
            g + ' [data-mobile-bottom-menu] > [data-bottom-menu-name].is-active,',
            g + ' [data-mobile-bottom-menu] > [data-bottom-menu-name].router-link-exact-active,',
            g + ' [data-mobile-bottom-menu] > [data-bottom-menu-name][aria-current="page"],',
            g + ' [data-mobile-bottom-menu] > [data-bottom-menu-name][aria-expanded="true"],',
            g + ' [data-mobile-bottom-menu] > [data-bottom-menu-name]:not([data-bottom-menu-name="home"]).router-link-active,',
            g + ' [data-mobile-bottom-menu] > [data-bottom-menu-name]:has(> .is-active),',
            g + ' [data-mobile-bottom-menu] > [data-bottom-menu-name]:has(> .router-link-exact-active),',
            g + ' [data-mobile-bottom-menu] > [data-bottom-menu-name]:has(> [aria-current="page"]),',
            g + ' [data-mobile-bottom-menu] > [data-bottom-menu-name]:has(> [aria-expanded="true"]),',
            g + ' [data-mobile-bottom-menu] > [data-bottom-menu-name]:not([data-bottom-menu-name="home"]):has(> .router-link-active) {',
            '    color: var(--al-m3-nav-active-fg, var(--primary, var(--input-border-focus, currentColor))) !important;',
            '}',

            g + ' [data-mobile-bottom-menu] > [data-bottom-menu-name].is-active::before,',
            g + ' [data-mobile-bottom-menu] > [data-bottom-menu-name].router-link-exact-active::before,',
            g + ' [data-mobile-bottom-menu] > [data-bottom-menu-name][aria-current="page"]::before,',
            g + ' [data-mobile-bottom-menu] > [data-bottom-menu-name][aria-expanded="true"]::before,',
            g + ' [data-mobile-bottom-menu] > [data-bottom-menu-name]:not([data-bottom-menu-name="home"]).router-link-active::before,',
            g + ' [data-mobile-bottom-menu] > [data-bottom-menu-name]:has(> .is-active)::before,',
            g + ' [data-mobile-bottom-menu] > [data-bottom-menu-name]:has(> .router-link-exact-active)::before,',
            g + ' [data-mobile-bottom-menu] > [data-bottom-menu-name]:has(> [aria-current="page"])::before,',
            g + ' [data-mobile-bottom-menu] > [data-bottom-menu-name]:has(> [aria-expanded="true"])::before,',
            g + ' [data-mobile-bottom-menu] > [data-bottom-menu-name]:not([data-bottom-menu-name="home"]):has(> .router-link-active)::before {',
            '    background: var(--al-m3-nav-indicator) !important;',
            '    border-color: var(--al-m3-nav-indicator-border) !important;',
            '    transform: translate(-50%, -50%) scale(1) !important;',
            '    opacity: 1 !important;',
            '}',

            /* Tighter screens keep comfortable margins and pill proportions */
            '@media (max-width: 360px) {',
            '    ' + g + ' [data-mobile-bottom-menu] {',
            '        width: calc(100% - 16px) !important;',
            '        max-width: calc(100% - 16px) !important;',
            '        padding: 5px 10px !important;',
            '        min-height: 58px !important;',
            '    }',
            '    ' + g + ' [data-mobile-bottom-menu] > [data-bottom-menu-name]::before {',
            '        min-width: 52px !important;',
            '        width: min(58px, calc(100% - 2px)) !important;',
            '        height: 44px !important;',
            '    }',
            '}',

            /* Mobile bottom clearance so page footer scrolls above the floating pill */
            '@media (max-width: 1024px) {',
            '    ' + g + ' body:has([data-mobile-bottom-menu]) {',
            '        padding-bottom: calc(82px + env(safe-area-inset-bottom, 0px)) !important;',
            '    }',
            '}'
        ].join('\n');
    }

    function ensureStyleInjected() {
        if (isIgnoredDomain() || isBottomSheetHidden()) {
            teardownStyle();
            return;
        }

        if (document.documentElement && document.documentElement.getAttribute(ROOT_ATTR) !== '1') {
            document.documentElement.setAttribute(ROOT_ATTR, '1');
        }

        syncThemeVars();
        attachHeadObserver();

        var existing = document.getElementById(STYLE_ID);
        if (existing) return;

        var styleEl = document.createElement('style');
        styleEl.id = STYLE_ID;
        styleEl.textContent = buildCss();

        var target = document.head || document.documentElement || document.body;
        if (target) {
            target.appendChild(styleEl);
        }
    }

    var syncScheduled = false;
    function scheduleSync() {
        if (syncScheduled) return;
        syncScheduled = true;
        var run = function() {
            syncScheduled = false;
            ensureStyleInjected();
        };
        if (typeof window.requestAnimationFrame === 'function') {
            window.requestAnimationFrame(run);
        } else {
            setTimeout(run, 16);
        }
    }

    function attachHeadObserver() {
        if (!window.MutationObserver || !document.head || window.__alM3NavHeadObserver) return;
        var headObserver = new MutationObserver(function(mutations) {
            for (var i = 0; i < mutations.length; i++) {
                var m = mutations[i];
                var nodes = [];
                if (m.addedNodes) {
                    for (var a = 0; a < m.addedNodes.length; a++) nodes.push(m.addedNodes[a]);
                }
                if (m.removedNodes) {
                    for (var r = 0; r < m.removedNodes.length; r++) nodes.push(m.removedNodes[r]);
                }
                for (var j = 0; j < nodes.length; j++) {
                    var n = nodes[j];
                    if (n && (n.id === HIDE_STYLE_ID ||
                              n.id === 'animelib-player-theme-colors-override' ||
                              n.id === STYLE_ID ||
                              n.tagName === 'STYLE' ||
                              n.tagName === 'LINK')) {
                        scheduleSync();
                        return;
                    }
                }
            }
        });
        headObserver.observe(document.head, { childList: true });
        window.__alM3NavHeadObserver = headObserver;
    }

    window.__animelibSyncFloatingBottomMenuTheme = function() {
        ensureStyleInjected();
        setTimeout(syncThemeVars, 60);
    };

    ensureStyleInjected();

    if (!window.__animelibFloatingBottomMenuInit) {
        window.__animelibFloatingBottomMenuInit = true;

        if (document.readyState === 'loading') {
            document.addEventListener('DOMContentLoaded', scheduleSync);
        }
        window.addEventListener('load', scheduleSync);
        window.addEventListener('popstate', scheduleSync);

        setTimeout(scheduleSync, 150);
        setTimeout(scheduleSync, 600);

        if (window.MutationObserver && document.documentElement) {
            var rootObserver = new MutationObserver(function() {
                scheduleSync();
            });
            rootObserver.observe(document.documentElement, {
                attributes: true,
                attributeFilter: ['data-theme', 'class']
            });
        }

        if (window.matchMedia) {
            try {
                var mq = window.matchMedia('(prefers-color-scheme: dark)');
                if (mq.addEventListener) {
                    mq.addEventListener('change', scheduleSync);
                } else if (mq.addListener) {
                    mq.addListener(scheduleSync);
                }
            } catch (e) {}
        }
    }
})();
