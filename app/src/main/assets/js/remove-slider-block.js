(function() {
    if (window.__animelibRemoveSliderBlockInjected) return;
    window.__animelibRemoveSliderBlockInjected = true;

    function injectHideStyle() {
        var styleId = 'animelib-hide-home-slider-style';
        var host = document.head || document.documentElement;
        if (host && !document.getElementById(styleId)) {
            var style = document.createElement('style');
            style.id = styleId;
            style.textContent = 'div.section[data-home-block="slider"] { display: none !important; }';
            host.appendChild(style);
        }
    }

    function removeSliderBlock() {
        var blocks = document.querySelectorAll('div.section[data-home-block="slider"]');
        for (var i = 0; i < blocks.length; i++) {
            blocks[i].remove();
        }
    }

    function init() {
        injectHideStyle();
        removeSliderBlock();

        if (!document.body || typeof MutationObserver === 'undefined') return;
        var observer = new MutationObserver(function(mutations) {
            for (var i = 0; i < mutations.length; i++) {
                var added = mutations[i].addedNodes;
                for (var j = 0; j < added.length; j++) {
                    var node = added[j];
                    if (node && node.nodeType === 1) {
                        if ((node.matches && node.matches('div.section[data-home-block="slider"]')) ||
                            (node.querySelector && node.querySelector('div.section[data-home-block="slider"]'))) {
                            removeSliderBlock();
                            return;
                        }
                    }
                }
            }
        });
        observer.observe(document.body, { childList: true, subtree: true });
    }

    if (document.readyState === 'loading') {
        document.addEventListener('DOMContentLoaded', init, { once: true });
    } else {
        init();
    }
})();
