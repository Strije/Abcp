# Тексты и экраны без выпуска версии

Что уже можно менять у установленного приложения, не собирая новый APK.

## 1. Тексты

Тексты приходят в `GET /v1/app-config` полем `texts` (объект «ключ → строка») и накладываются
на зашитые в код значения. Приоритет:

1. строка `texts.ключ=значение` на странице `avtodrug92.ru/api` (правится в ABCP, без сервера);
2. `texts` с сервера (`/config texts.ключ значение` в боте `@av92_bot`);
3. значение по умолчанию в коде (`AppConfig.text("ключ", "…")`).

Ответ сервера и страница кэшируются: без сети работает последняя удачная копия, до неё — код.
Пришла новая копия — открытые экраны перерисовываются сами.

В коде:

```kotlin
Text(AppConfig.text("home.search_hint", "Артикул, VIN или госномер"))
```

### Ключи

| Ключ | Где |
| --- | --- |
| `tab.home`, `tab.garage`, `tab.orders`, `tab.cart` | подписи нижнего меню (4 вкладки; `tab.search` больше не используется — поиск в шапках и полем-триггером на главной) |
| `home.greeting`, `home.login`, `home.search_hint` | главная: приветствие, вход, поле-триггер поиска |
| `home.tile.vin.*`, `home.tile.chat.*` | строки-действия главной («Подбор по авто», «Спросить менеджера»); `home.tile.orders.*`, `home.tile.cart.title`, `home.cart_count`, `home.cart_empty` — прежние плитки, убраны из главной |
| `home.balance`, `home.debt`, `home.credit_limit`, `home.no_debt` | баланс и долг на главной |
| `home.stores.title` | заголовок «Наши магазины» |
| `home.notice_open` | озвучка ссылки в объявлении на главной |
| `news.title`, `news.on_site`, `news.open`, `news.item_default` | блок новостей, кнопка «На сайте» и озвучка карточки в TalkBack (заголовок новости или «Новость или акция») |
| `onboarding.1…4.title`, `onboarding.1…4.text` | приветствие |
| `onboarding.skip`, `onboarding.next`, `onboarding.start`, `onboarding.start_no_push` | кнопки приветствия |
| `onboarding.slide_of` | озвучка точек-индикаторов в TalkBack: «Слайд {0} из {1}» |
| `checkout.title`, `checkout.comment`, `checkout.submit`, `checkout.sending` | оформление заказа |
| `checkout.payment`, `checkout.shipment_method`, `checkout.pickup`, `checkout.delivery`, `checkout.pickup_place`, `checkout.address`, `checkout.date`, `checkout.other_date`, `checkout.show_items`, `checkout.hide_items` | подписи и переключатели оформления |
| `checkout.done`, `checkout.maybe_done`, `checkout.leftover`, `checkout.my_orders`, `checkout.empty_basket`, `checkout.empty_hint`, `checkout.load_error`, `checkout.summary`, `checkout.ready_at` | экран после оформления и пустая корзина |
| `checkout.terms`, `checkout.terms.url`, `checkout.terms.link_text`, `checkout.terms_required` | галочка согласия |
| `checkout.missing.payment/shipment/office/address/date` | подсказки, что ещё не выбрано перед подтверждением |
| `checkout.broken`, `checkout.maybe_created`, `checkout.partial_error`, `checkout.partial_baskets`, `checkout.not_placed`, `checkout.changed_notice` | ошибки и предупреждения при подтверждении заказа |
| `checkout.transfer_note` | примечание, когда самовывоз оформлен из другого офиса внутри города (к сроку +24 часа) |
| `checkout.no_return_confirm` | пояснение в таблице подтверждения, когда среди позиций заказа есть невозвратные (кнопка «Ок» — `common.ok`) |
| `checkout.address_error`, `checkout.add_address_adding` | новый адрес доставки (выключен по умолчанию) |
| `checkout.check_manager` | галочка «разрешить проверку менеджером» |
| `checkout.site_fields` | `on` — передавать поля сайта прямо в API (по умолчанию `off`) |
| `cart.*` | корзина: заголовок, «Оформить», «Удалить…», диалоги, `cart.load_error`, `cart.rebuild_failed`, `cart.clear_error`, `cart.stock_limit` (сообщение при попытке превысить остаток), `cart.qty_minus` / `cart.qty_plus` (озвучка «−»/«+»), `cart.badge_qty.one/_few/_many` (озвучка значка корзины: «Корзина, N позиция/позиции/позиций») |
| `offers.*` | выдача: «Показать все варианты», «Спросить менеджера», «В корзину», фильтры; `offers.in_cart`, `offers.all_in_cart`, `offers.add_none` — остаток с учётом уже лежащего в корзине; `offers.stars_action` — озвучка ★; `offers.reset_filters` — «Сбросить фильтры» в строке фильтров и пустой выдаче; `offers.login_to_cart` — призыв войти в шторке «В корзину» для гостя; `offers.qty_label` — подпись «Количество» слева от степпера, `offers.qty` — «{0} шт.» в степпере, `offers.advice_open` — озвучка карточки «С этим товаром покупают», `offers.photo_n` — озвучка фото в просмотрщике («Фото {0} из {1}») |
| `offers.sort.*`, `offers.term.*` | сортировка («Быстрее», «Дешевле») и срок («Сегодня», «До 3 дней») |
| `offers.legend_open`, `offers.legend_title`, `offers.legend_intro` | вход и заголовок расшифровки значков (ⓘ в шапке выдачи) |
| `offers.legend.reliable_title/_text`, `.partner_title/_text`, `.third_title/_text`, `.pay_title/_text`, `.return_title/_text`, `.no_return_text`, `.used_text` | расшифровка значков поставщиков |
| `no_return.title`, `no_return.col_item`, `no_return.col_return` | общий диалог подтверждения невозвратного товара: заголовок и колонки таблицы «Товар / Возврат»; `offers.no_return_confirm` — пояснение при добавлении из выдачи |
| `offers.loading`, `offers.load_error`, `offers.own_section`, `offers.analogs_section`, `offers.own_empty_term`, `offers.own_empty_warranty`, `offers.own_empty`, `offers.new_search_text`, `offers.frequent_warning`, `offers.added`, `offers.go_to_cart`, `offers.add_error`, `offers.not_added_title`, `offers.check_cart_title`, `offers.cart_unknown`, `offers.guest_prices` | подписи и сообщения выдачи |
| `orders.*` | заказы: вкладки, «Сумма», «Долг», «Оплатить», `orders.pull_hint`, `orders.pay_error`, `orders.open` — озвучка нажатия на карточку заказа («Открыть заказ») |
| `order.*` | карточка заказа: «Отменить позицию», «Купить ещё», «Повторить заказ», `order.status_details_action`, `order.repeat_limited` (остаток при повторе), `order.repeat_error` / `order.repeat_add_error` (подбор для повтора и добавление в корзину не удались), `order.no_return_confirm` (подтверждение невозвратных позиций при повторе заказа) |
| `garage.*` | гараж: `garage.title`, «Найти авто», «Подобрать запчасти» (`garage.pick`, `garage.pick_open`), `garage.loading`, `garage.empty_title`, `garage.empty_hint`, `garage.load_error`, `garage.delete_error`, `garage.stale_list`, `garage.delete`, `garage.delete_title`, `garage.favorite`, `garage.favorite_hint`, `garage.star_hint`, `garage.untitled`, `garage.copy`, `garage.field.vin` / `.frame` / `.plate`, `garage.year`, `garage.mileage`, `garage.no_id_hint` |
| `login.*`, `account.*` | вход (`login.enter_credentials`, `login.server_error`, `login.logo`), регистрация, восстановление пароля, `account.email_bad`, `account.name_required`, `account.mobile_required`, `account.password_prefix`, `account.register_*`, `account.restore_*`, `account.pw.*`, `account.policy`, `account.policy_open`, `account.new_password`, `account.save_password`, `account.get_code` |
| `order.stage.*`, `order.status.*`, `order.warn.*`, `order.expected.*` | этапы, подсказки статусов и предупреждения заказа; `order.not_found`, `order.load_error`, `order.stage_line`, `order.ready_partial`, `order.positions_word`, `order.step_created`, `order.history_*` |
| `error.*` | подсказки ошибок ABCP (`error.basket_changed`, `error.credit_limit`, `error.stop_list`, `error.min_sum*`, `error.multiplicity*`, `error.not_available*`, `error.empty_basket`, `error.service_down`, `error.common`, `error.abcp_*`) и сети (`error.offline`, `error.timeout`, `error.connection_lost`, `error.net_*`) |
| `notification.*`, `notifications.*`, `push.*` | уведомления и каналы: `notification.channel.*`, `notification.order_*`, `notification.news_*`, `notification.positions`, `notification.route_point`; лента уведомлений: `notifications.title`, `notifications.setup`, `notifications.empty` (пустая лента: статусы, ответы менеджера, акции), `notifications.order` («Заказ № {0}»), `notifications.kind.chat` / `notifications.kind.promo` (подписи записей ленты), `notifications.open_order` / `notifications.open_chat` / `notifications.open_link` (действие по нажатию и озвучка TalkBack); `notifications.badge.one/_few/_many` (озвучка колокольчика с числом непрочитанных), `push.chat_default`, `push.fallback_title` |
| `push.status_one`, `push.status_many`, `push.item_line`, `push.ready_title`, `push.ready_part`, `push.ready_body`, `push.ready_where`, `push.pay_title`, `push.pay_body`, `push.delay_title`, `push.delay_body` | заголовки и тексты push-уведомлений, которые формирует сервер (`push.py`) |
| `push.pickup.today_until`, `push.pickup.today_from`, `push.pickup.tomorrow`, `push.pickup.day_from`, `push.pickup.mon…sun`, `push.pickup.unknown` | подсказка «сегодня до… / завтра с…» в push «Готово к выдаче» |
| Цвет статуса в ленте | push с позициями может нести ABCP-цвет: третьим элементом строки `items` (`["VAG 04E115561H","В пути","#FFFF00"]`) или полем `statusColor` в `data` на все позиции. Приложение сохраняет его в ленте и красит точку; без цвета точка нейтральная. Текст статуса цветом не красится |
| `notif.autostart.*`, `notif.intro`, `notif.step4` | памятка по настройке уведомлений на прошивках |
| `server.*`, `update.*` | ошибки сервера/обновлений (`server.not_configured`, `server.error_code`, `server.offline`, `server.no_response`, `server.login_failed`, `server.empty_response`, `update.server_unavailable`, `update.download_failed`, `update.empty_response`, `update.file_corrupt`, `update.size_mb`) |
| `date.month.1…12`, `date.weekday.short.1…7`, `pickup.*` | месяцы, дни недели и формулировки сроков выдачи (`pickup.unknown`, `pickup.today_*`, `pickup.tomorrow_*`, `pickup.day_from`, `pickup.day_with_weekday`, `pickup.approx_after`, `pickup.weekday.*`, `pickup.date_base`) |
| `stock.available`, `stock.checking`, `scan.*` | наличие и подписи распознавания фото (`scan.plate`, `scan.frame`, `scan.vin`, `scan.photo_*`) |
| `laximo.attr.*`, `laximo.side.*`, `laximo.error.*`, `laximo.no_name`, `laximo.fallback_*` | атрибуты детали, стороны, ошибки каталога и запасные названия |
| `search.*`, `vin.*` | поиск по номеру (`search.error`, `search.photo_empty`, `search.photo_error`, `search.photo_open_error` — камера/галерея недоступны, `search.no_offers`, `search.suppliers.*`, `search.open_offers` — озвучка карточки бренда) и по автомобилю (`vin.open_pick` — озвучка карточки машины) |
| `laximo.*` | подбор по авто: «Все узлы», «Схема», «Сбросить», карточка детали, подсказки схемы, `laximo.loading`, `laximo.units_title`, `laximo.quick_unavailable`, `laximo.open_all_units`, `laximo.search_empty` |
| `waiting.search`, `waiting.suppliers`, `waiting.slow`, `waiting.almost`, `common.loading` | ожидание поиска и первая загрузка экрана |
| `cart.loading`, `cart.empty_hint`, `orders.loading`, `orders.empty_hint`, `orders.empty_active_hint`, `orders.empty_done_hint` | загрузка и пустые состояния корзины и заказов |
| `garage.loading`, `garage.empty_title`, `garage.empty_hint`, `order.loading`, `checkout.loading`, `common.find` | гараж, заказ, оформление |
| `screen.loading`, `screen.load_error`, `screen.not_found`, `news.loading`, `chat.loading`, `chat.error`, `search.searching` | экраны с сервера, новости, чат, поиск |
| `vin.loading`, `vin.enter`, `vin.photo_hint`, `vin.photo_empty`, `vin.photo_error`, `vin.no_camera`, `vin.no_gallery`, `vin.searching`, `vin.try_article` | поиск по VIN, распознавание фото и переход «Искать как артикул», если номер не нашёлся как машина |
| `warranty.*` | шторка гарантии: рейтинг (`warranty.rating_short`), условия, памятка, ссылки, `warranty.open` (озвучка плашки) |
| `vpn.*` | карточка «Включён VPN» и подсказка в ошибках связи |
| `battery.*` | карточка про экономию батареи после заказа |
| `access.*` | заявка на доступ к API ABCP |
| `profile.*` | профиль: `profile.email`, `profile.version`, `profile.check_updates`, `profile.password_changed` |
| `chat.*` | чат: поле ввода, счётчик символов, `chat.greeting`, `chat.send`, `chat.not_sent`, `chat.retry_send` (озвучка нажатия на недоставленный пузырь), заголовок и подсказка MAX |
| `web_screens.<имя>`, `web_screen.title`, `web_screen.title.<имя>`, `web_screen.loading`, `web_screen.error`, `web_screen.unavailable` | универсальные веб-экраны (`avtodrug92://web/<имя>`): карта https-адресов в `/v1/app-config`, заголовок и состояния; `avtodrug92://kirill` — алиас на `web/kirill` |
| `flags.news_site_button` | кнопка «На сайте» в просмотре новости: `on` (по умолчанию) / `off` — включается и выключается на сервере без релиза |
| `flags.orders_format_p` | список заказов с позициями и частичной готовностью (`on` по умолчанию); `off` возвращает старый запрос заказов без позиций — переключается на сервере без релиза |
| `orders.limit` | сколько заказов запрашивать у ABCP (число 50–500, по умолчанию 200); при отказе ABCP приложение само повторяет запрос с 50 |
| `images.batch` | сколько позиций запрашивать за раз у `/v1/images` (число 1–40, по умолчанию 10); сервер обрабатывает не больше этого числа и сам регулирует частоту запросов к источнику фото |
| `kirill.title`, `kirill.loading`, `kirill.error`, `kirill.unavailable` | экран AI-консультанта Кирилла внутри приложения (`avtodrug92://kirill`); адрес страницы с ключом задаётся полем `consult_url` или `web_screens.kirill` в `/v1/app-config` |
| `update.*` | окно обновления, `update.check_failed`, `update.up_to_date`, `update.default_text` |
| `common.*` | «Отмена» (`common.cancel`), «Ок» (`common.ok`), «Повторить», «Понятно», «Удалить» (`common.delete`), «Закрыть», «Обновить» (`common.update`), «Проверяем…» (`common.checking`), «Отправляем…» (`common.sending`), «Найти» (`common.find`), «Очистить» (`common.clear`), «Назад» (`common.back`), `common.search_action`, `common.app_name`, «Скопировано» (`common.copied`, тост после копирования VIN / кузова / госномера в гараже), `common.no_return`, `common.used`, `common.photo_open`, `common.prices_and_analogs`, `common.to_top` (озвучка кнопки «Наверх» поверх длинных списков поиска и выдачи), `common.clip_phone` (подпись скопированного телефона в буфере) |
| `home.quick.*`, `profile.title`, `notifications.title`, `chat.call`, `chat.share_*`, `chat.greeting`, `chat.send`, `chat.not_sent` | быстрые разделы главной, профиль, чат и передача данных в чат |
| `screen.demo.*`, `warranty.rating_short`, `order.status_details_action` | демо-экран с сервера, озвучка рейтинга и статуса |
| `ui.notice_open`, `ui.accordion_open`, `ui.accordion_closed`, `ui.accordion_expand`, `ui.accordion_collapse` | экраны с сервера: озвучка нажатия на объявление и аккордеон (действие и состояние «Развёрнуто»/«Свёрнуто») |

В тексте можно писать `{0}`, `{1}` — подставятся значения:

```
/config texts.offers.add_to_cart В корзину · {0}
/config texts.orders.active Активные ({0})
/config texts.order.title Заказ № {0}
```

Примеры:

```
/config texts.home.search_hint Номер, VIN или госномер
/config texts.onboarding.1.text Новый текст первого слайда
```

Числа со склонением задаются тремя ключами — `*.one`, `*.few`, `*.many` (1 / 2–4 / 5–20):

```
/config texts.chat.counter.one Остался {0} символ
/config texts.chat.counter.few Осталось {0} символа
/config texts.chat.counter.many Осталось {0} символов
/config texts.account.phone_left.one Ещё {0} цифра
/config texts.account.phone_left.few Ещё {0} цифры
/config texts.account.phone_left.many Ещё {0} цифр
```

На странице `avtodrug92.ru/api` — те же ключи строками:

```
texts.home.search_hint=Номер, VIN или госномер
```

Ключи только латиницей, цифрами, точкой и подчёркиванием, до 60 знаков; значение — до 500.
Незнакомый ключ на странице игнорируется, неверное значение не затирает прежнее.

Новый ключ не нужно объявлять на сервере: `/config` добавит его в `app_config.json`, и приложение
подхватит, если знает такой ключ. Ключи, которых приложение не знает, просто лежат в настройках
и ни на что не влияют — их можно добавлять заранее.

## 2. Экраны с сервера (server-driven UI)

Приложение умеет рисовать экран, описанный JSON-ом. Экран лежит на сервере
(`STATE_DIR/ui/<имя>.json`), отдаётся `GET /v1/ui/<имя>` и открывается ссылкой:

```
avtodrug92://ui/promo_ny
```

Ссылку можно положить в push («ссылка: avtodrug92://ui/promo_ny»), в кнопку другого экрана
или в рассылку. Встроенная проверка без сервера: `avtodrug92://ui/demo`.

### Формат

```json
{
  "schema": 1,
  "title": "Новогодняя акция",
  "blocks": [
    { "type": "text", "text": "Скидка 15%", "style": "h1", "align": "center" },
    { "type": "text", "text": "На тормозные колодки", "style": "muted" },
    { "type": "image", "url": "https://avtodrug92.ru/p/ny.jpg", "height": 200 },
    { "type": "notice", "text": "Только до 31 декабря",
      "action": { "type": "screen", "value": "promo_terms" } },
    { "type": "bullets", "items": ["Подберём по VIN", "Привезём за 1–3 дня"] },
    { "type": "accordion", "title": "Доставка", "text": "По Севастополю — 1–2 дня…", "open": false },
    { "type": "gallery", "items": [
      { "url": "https://avtodrug92.ru/p/1.jpg", "height": 140 },
      { "url": "https://avtodrug92.ru/p/2.jpg", "height": 140 }
    ] },
    { "type": "row", "blocks": [
      { "type": "button", "text": "Подобрать", "action": { "type": "deeplink", "value": "avtodrug92://vin" } },
      { "type": "button", "text": "Позвонить", "style": "secondary",
        "action": { "type": "phone", "value": "+79782195625" } }
    ] },
    { "type": "divider" },
    { "type": "button", "text": "Все акции", "style": "text",
      "action": { "type": "url", "value": "https://avtodrug92.ru/news" } }
  ]
}
```

Блоки: `text`, `image`, `button`, `notice`, `accordion`, `gallery`, `card`, `row`, `bullets`, `divider`, `spacer`.
Стили текста: `h1`, `h2`, `body`, `caption`, `muted`; выравнивание: `start`, `center`.
Кнопки: `primary`, `secondary`, `text`. Аккордеон: `title`, `text`, `open`; галерея: до 10 картинок.

Действия:

| `type` | `value` | Что делает |
| --- | --- | --- |
| `url` | `https://…` | браузер |
| `deeplink` | `avtodrug92://…` | экран приложения (поиск, чат, заказ, VIN, другой экран) |
| `search` | номер | поиск по номеру |
| `offers` | номер, `extra` — бренд | сразу цены |
| `phone` | `+7XXXXXXXXXX` | звонок |
| `copy` | текст | в буфер обмена |
| `screen` | имя экрана | другой экран с сервера |

Границы: 80 блоков, вложенность 4, текст 2000, заголовок аккордеона 120, галерея — до 10 картинок,
JSON 20 КБ, имя экрана — `[a-z0-9_-]` до 40. Ссылки только `https://` (картинки и переходы),
HTML и скрипты не поддерживаются. Битый блок пропускается, битый экран не открывается — приложение
остаётся на кэше.

### Изменение с телефона

```
/ui                         — список экранов
/ui promo_ny                — показать JSON
/ui promo_ny {json}         — сохранить (проверка схемы, ошибка с путём до поля)
/ui promo_ny удалить        — удалить
```

Большой экран удобнее положить файлом: `STATE_DIR/ui/promo_ny.json` на сервере.

## 3. Галочки на оформлении заказа

В приложении две галочки, обе по умолчанию выключены («нет») — выпуск ничего не меняет.

**Согласие с условиями.** Показывается, если задан текст; пока не отмечена — заказ не отправляется.

```
/config texts.checkout.terms Я согласен с условиями договора оферты
/config texts.checkout.terms.url https://avtodrug92.ru/dogovor-oferta
/config texts.checkout.terms.link_text Договор оферты
```

**«Разрешить проверку менеджером».** Показывается, если задан текст:

```
/config texts.checkout.check_manager Разрешаю менеджеру проверить заказ
```

Выключить обратно: `/config texts.checkout.terms нет` (или `checkout.check_manager`).

### Куда уходят галочки

Важно не путать два разных запроса:

- `POST https://avtodrug92.ru/cart?ordercomplete` — форма **сайта** (с CSRF-токеном `tokenAcceptOrder`);
- `POST https://id25202.public.api.abcp.ru/basket/order` — **публичный API ABCP**, с которым работает приложение.

Поля `allow_checking_manager` и `additionalOrderTermsAccepted` есть в форме сайта, но **в документации
`basket/order` их нет** (там только `paymentMethod`, `shipmentMethod`, `shipmentAddress`, `shipmentOffice`,
`shipmentDate`, `comment`, `basketId`, `wholeOrderOnly`, `positionIds`, `clientOrderNumber`). Поэтому
по умолчанию приложение **не** шлёт их в API: неизвестное поле могут проигнорировать (галочка не сработает)
или отклонить заказ с ошибкой 4.

Что происходит по умолчанию: после оформления приложение отправляет отметки на наш сервер
(`/v1/orders/{номер}/app-note`), а сервер дописывает их в **заметку заказа** документированным способом
(`cp/order` → `notes`). Менеджер видит в ABCP: «📱 Оформлен через приложение … · проверка менеджером ·
согласие с условиями». Это работает уже сейчас и не рискует оформлением заказа.

Если ABCP подтвердит, что публичный API принимает эти поля, включите передачу **без нового релиза**:

```
/config texts.checkout.site_fields on
```

Тогда в `basket/order` уйдут `allow_checking_manager=1` (или `0`) и `additionalOrderTermsAccepted=on`.
До подтверждения держите `off`.

Сам элемент (галочка) — это код приложения, поэтому один релиз, который его добавляет, нужен.
Дальше текст, показ, скрытие и способ передачи — без релиза.

### Новый адрес доставки (по умолчанию выключено)

Пока доставки нет, блок скрыт. Когда понадобится — включите строкой (текст станет подписью кнопки):

```
/config texts.checkout.add_address Добавить адрес
```

Кнопка появится в шаге «Адрес доставки», если ABCP не запрещает создание новых адресов
(`basket/options → disallow_new_shipment_address`). Адрес создаётся через `basket/shipmentAddress`.
Сопутствующие ключи: `checkout.add_address_title`, `checkout.add_address_hint`, `checkout.add_address_save`.

Пакетный `advices/batch` (`AbcpShop.advicesBatch`) тоже заложен в коде, но в интерфейсе пока не используется.

## 3.1. Магазины и город

Приложение работает с магазинами из настроек (`stores`) одного города (`city`). Выбора города между
магазинами нет: раньше он включался флагом `flags.city_choice` и поддержкой `city` у магазина, теперь
удалён из приложения. Магазины, чат, регистрация и офисы в оформлении показывают все магазины из настроек;
`officeName` показывает адрес магазина без города.

## 4. Что по-прежнему требует релиза

- новый **вид** блока или элемента (форма, выбор из списка, чекбокс с другим смыслом, анимация);
- логика, которая уходит в ABCP (новое поле заказа, оплата, статусы);
- перестановка блоков на «боевых» экранах (корзина, оформление, выдача) — там порядок и проверки
  важнее гибкости.

Если понадобится менять вообще всё, включая вёрстку, — следующий уровень: раздел в WebView
(React/HTML на `avtodrug92.ru`). Он даёт полную свободу, но теряет нативность и офлайн;
это отдельное решение, не замена текущему механизму.

## 5. Обновления

- **`direct` (APK с сайта).** При открытии главного экрана — проверка `/v1/app/latest`, не чаще раза в 6 часов;
  «Позже» — сутки. Плюс раз в сутки WorkManager проверяет в фоне и показывает уведомление
  «Доступно обновление» (канал «Обновления»). Нажатие открывает приложение, дальше обычное окно.
- **`ruStore`.** При открытии RuStore SDK сразу предлагает обновление. Отдельного фонового уведомления нет:
  RuStore может прислать своё, если у пользователя включены его уведомления. Дополнительно можно отправить
  push из бота — `/push Вышла версия 1.0.N`.
- **`min_version` в настройках.** На главной появляется карточка «Обновите приложение». Это не push:
  человек увидит её при открытии.
- **AppMetrica.** События `update_shown`, `update_downloaded`, `update_install`, `update_notified` —
  видно, сколько людей доходит до окна и установки.
- **Тексты.** `update.available`, `update.version`, `update.permission`, `update.install`, `update.downloading`,
  `update.update`, `update.later`, `update.error`, `update.notify_title`, `update.notify_text`.

## 6. Проверка

- Разбор JSON и тексты: `UiScreenParserTest`, `AppConfigTest`, `PageConfigTest`, `DeepLinkTest`.
- Заметка с галочками: `tests/test_api.py::test_app_note_only_own_order_and_once`.
- Локально: `gradlew :app:testDirectDebugUnitTest` — 155 тестов.
- Сервер: `pytest -q tests/test_app_config.py tests/test_ui_screens.py tests/test_api.py` — 130 тестов.
