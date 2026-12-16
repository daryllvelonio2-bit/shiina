# Card and link structure

Article cards are in the page's `.news-list li` (fall back to `ul li` if unavailable); each card contains an official-account name and a redirect href.

In a batch of results, if there are at least two non-empty, mutually distinct links, links can serve as the entry to distinguish cards; if duplicates appear, or the whole batch has only one, links cannot distinguish cards, and a result can then be located only by the search-page address, keywords and card text.

Redirect hrefs are encrypted, short-lived, and the same address may be reused by multiple items. Account names are self-claimed names and do not represent real-name entities.
