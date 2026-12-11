package com.kaivoflow.core.rpa.catalog.guides

import com.kaivoflow.core.rpa.catalog.ActionGuide

/** (i) help for the UI automation actions. */
internal object UiAutomationGuides : GuideBook() {
    override val all: Map<String, ActionGuide> = mapOf(
    "UI.Tap" to g(
        "Pick the element (from the UI elements pane, or capture a new one on the app's screen).",
        "Choose tap, long press or double tap.",
        example = "Open app Messages → Tap UI element Button 'New chat'.",
        tip = "The step waits up to 10 seconds for the element to appear (change it under Advanced).",
    ),
    "UI.Scroll" to g(
        "Choose the main list on screen, or pick one list.",
        "Choose the direction.",
        "Scroll once, until an element shows, or to the end.",
        example = "Scroll down until Text 'Privacy' is on screen → Tap UI element Text 'Privacy'.",
    ),
    "UI.SelectTab" to g(
        "Pick the tab.",
        example = "Select tab 'Calls' in the Phone app. Nothing happens if Calls is already open.",
    ),
    "UI.SelectMenuOption" to g(
        "Pick the button that opens the menu (often ⋮), or leave it empty if the menu is already open.",
        "Type the option's words. For a sub-menu, separate the steps with >.",
        example = "Menu button ⋮, option \"Settings > Privacy\": opens the menu, taps Settings, then Privacy.",
    ),
    "UI.Drag" to g(
        "Pick the element to drag and the element to drop it on.",
        example = "Drag the task 'Buy milk' onto the 'Done' column.",
    ),
    "UI.ExpandCollapse" to g(
        "Pick the section, choose expand or collapse.",
        example = "Expand 'Advanced settings' to see the options inside.",
    ),
    "UI.PhoneButton" to g(
        "Choose the button.",
        example = "Press the Back button to close a pop-up; Lock the screen at the end of a night-time flow.",
    ),
    "Control.IfScreen" to g(
        "Choose: has / doesn't have an element, or has / doesn't have some text.",
        "Pick the element, or type the text.",
        "Put the steps for that case between If screen contains and End.",
        example = "If the screen has the text \"No internet\" → Stop flow with an error.",
    ),
    "UI.WaitForScreen" to g(
        "Choose what to wait for: an element or some text to appear (or go away).",
        "Keep \"Give up after a while\" on so it never waits forever.",
        example = "Press Button 'Search' → Wait until the screen has the text \"results\" → Extract data from screen.",
    ),
    "UI.GetScreenDetails" to g(
        "Add the step; the details go into ScreenDetails.",
        example = "%ScreenDetails.App% tells which app is open; %ScreenDetails.Text% lists every text on screen.",
    ),
    "UI.GetElementDetails" to g(
        "Pick the element.",
        "Choose what to read: its text, whether it's there, where it is, enabled, ticked, or everything.",
        example = "Read the text of Text 'Balance' → If %AttributeValue% … to act on the amount shown.",
    ),
    "UI.GetChecked" to g(
        "Pick a group of checkboxes (or one checkbox).",
        example = "In a settings list, get the names of the switches that are on.",
    ),
    "UI.GetSelectedRadio" to g(
        "Pick the group of radio buttons (or one).",
        example = "Read which delivery option is chosen: SelectedOption becomes \"Express\".",
    ),
    "UI.Extract" to g(
        "Choose a list (one row per item) or the whole screen (every text).",
        "For a long list, switch on \"Scroll to collect more rows\".",
        example = "Pick the chats list → ExtractedData becomes a table: each chat's name, last message and time in columns.",
        tip = "Then use Write to CSV file to save it, or For each to go through the rows.",
    ),
    "UI.Screenshot" to g(
        "Choose the whole screen or one element.",
        "Optionally pick where to save the picture.",
        example = "After paying, take a screenshot of the receipt and save it as Pictures/receipt.png.",
    ),
    "UI.FocusField" to g(
        "Pick the text field.",
        example = "Focus the search box so the keyboard opens.",
    ),
    "UI.FillField" to g(
        "Pick the text field.",
        "Type the text; use {x} to put variables in it.",
        "Choose: replace what's there, or add to the end.",
        example = "Fill Text field 'Message' with \"Hi %Name%, your order %Order% is ready\" → Press Button 'Send'.",
    ),
    "UI.PressButton" to g(
        "Pick the button.",
        example = "Press Button 'OK' to close a dialog.",
    ),
    "UI.SelectRadio" to g(
        "Pick the radio button to choose.",
        example = "Choose 'Cash on delivery' on a checkout screen.",
    ),
    "UI.SetCheckbox" to g(
        "Pick the checkbox or switch.",
        "Choose ticked, unticked, or the other way round.",
        example = "Make the switch 'Wi-Fi' on; nothing changes if it's already on.",
    ),
    "UI.SetDropDown" to g(
        "Pick the drop-down.",
        "Choose by words or by position, and type the option.",
        example = "Choose \"India\" in Drop-down 'Country'.",
    ),
    "Control.IfImage" to g(
        "Pick the image (capture it in the Images pane: open the screen, drag a box around the picture).",
        "Choose: is on screen, or isn't.",
        "Put the steps for that case between If image and End.",
        example = "In a game: If image 'Reward button' is on screen → Tap image 'Reward button'.",
        tip = "If it's missed, raise the Tolerance under Advanced a little (e.g. 15).",
    ),
    "UI.WaitForImage" to g(
        "Pick the image and choose appear or disappear.",
        "Keep \"Give up after a while\" on so it never waits forever.",
        example = "Wait until image 'Loading spinner' disappears → the page has finished loading.",
    ),
    "HTTP.Download" to g(
        "Type the web address (or put a %variable% in it).",
        "Choose: the page's text into a variable, or save it as a file.",
        "For a file, pick the folder (it keeps its name) or a full file path.",
        example = "Download https://example.com/menu.pdf to the Download folder, then Print %DownloadedFile%.",
    ),
    "HTTP.CallService" to g(
        "Type the API address and choose the method (GET to read, POST to send).",
        "Add headers if the API asks for them, one per line, like Authorization: Bearer %Token%.",
        "For POST, write the body, often JSON like {\"name\": \"%Name%\"}.",
        example = "GET https://api.github.com/repos/kotlin/kotlinx.coroutines → %ResponseJson.stargazers_count% is the number of stars.",
        tip = "JSON answers are also read into ResponseJson, so you can use %ResponseJson.field% directly.",
    ),
    "HTTP.CallSoap" to g(
        "Type the service address and its SOAP action.",
        "Paste the XML request (the whole envelope).",
        example = "Send a currency-rate request to a bank's SOAP service and read the rate from SoapServiceResponse.",
    ),
    "Web.Open" to g(
        "Type the web address.",
        "The page opens in KaivoFlow's browser in the background, signed in like the browser.",
        "The tab is saved as %Browser%; the next browser steps use it.",
        example = "Open web page https://example.com/weather → Extract data from web page (all the text).",
        tip = "Sign in to a site once in the KaivoFlow browser; flows are then signed in too.",
    ),
    "Web.UseTab" to g(
        "Type words from the tab's address or title.",
        example = "Use the open tab whose address contains \"cart\" to go back to the shopping cart tab.",
    ),
    "Web.GoTo" to g(
        "Choose: an address, back, forward or reload.",
        example = "Go to https://example.com/orders?page=%Page% inside a loop to visit every page.",
    ),
    "Web.Close" to g(
        "Add it when the flow is done with the page.",
        example = "Close tab %Browser% at the end, so tabs don't pile up.",
    ),
    "Web.Show" to g(
        "Add it to see the page in the browser screen.",
        example = "After filling a long form, Show web page so you can check it and press Pay yourself.",
    ),
    "Web.Click" to g(
        "Type what the link or button says (like Sign in), or choose CSS selector / XPath.",
        "If several match, set which one under Advanced.",
        example = "Click \"Next\" → the next page loads before the flow goes on.",
        tip = "It waits up to 10 seconds for the element to appear.",
    ),
    "Web.Hover" to g(
        "Type what the menu says.",
        example = "Hover over \"Products\" so its menu opens, then Click \"Laptops\".",
    ),
    "Web.Fill" to g(
        "Type the field's label or placeholder, like Email or Search.",
        "Type the text (use {x} for variables).",
        "Switch on \"Press Enter\" to send a search.",
        example = "Fill \"Search\" with \"%Product%\" and press Enter → results load.",
    ),
    "Web.Focus" to g(
        "Type the field's label or placeholder.",
        example = "Focus \"Password\" before a script fills it.",
    ),
    "Web.SetCheckbox" to g(
        "Type the checkbox's label.",
        "Choose ticked, unticked or the other way round.",
        example = "Tick \"I agree to the terms\".",
    ),
    "Web.SelectRadio" to g(
        "Type the option's label.",
        example = "Choose \"Large\" in a size choice.",
    ),
    "Web.SetDropDown" to g(
        "Type the drop-down's label.",
        "Choose by words, position or value, and type the option.",
        example = "Choose \"Maharashtra\" in \"State\".",
    ),
    "Control.IfWebPage" to g(
        "Choose: has / doesn't have some text, or an element.",
        "Put the steps for that case between it and End.",
        example = "If the page has the text \"Out of stock\" → Stop flow; otherwise Click \"Add to cart\".",
    ),
    "Web.WaitFor" to g(
        "Choose what to wait for: text or an element appearing (or going away).",
        example = "Click \"Search\" → Wait until the page has the text \"results\".",
    ),
    "Web.GetPageDetails" to g(
        "Choose what to read: title, address, text, HTML, or everything.",
        example = "Read the page's address after signing in, to check you landed on the dashboard.",
    ),
    "Web.GetElementDetails" to g(
        "Say which element (its words or a selector).",
        "Choose what to read: text, value, link, picture address, disabled, or an attribute.",
        example = "Read the text of \".price\" (CSS) → %AttributeValue% is the product's price.",
    ),
    "Web.Extract" to g(
        "Choose what to collect: a table, repeating items, all links, or the text.",
        "For items, give the CSS of one item, and optionally columns like Price = .price.",
        "To collect several pages, type the Next button's words under Advanced.",
        example = "Collect table 1 from a cricket score page → DataFromWebPage → Write to CSV file.",
    ),
    "Web.RunScript" to g(
        "Write JavaScript that runs inside the page and ends with return …",
        example = "return [...document.querySelectorAll('h2')].map(h => h.innerText) → Result is a list of all headings.",
    ),
    "Web.Screenshot" to g(
        "Choose the page or one element.",
        "Optionally pick where to save the picture.",
        example = "Take a screenshot of the order confirmation and save it as Pictures/order.png.",
    ),
    "Web.DownloadLink" to g(
        "Say which link (its words or a selector).",
        "Pick the folder to save into.",
        example = "Download \"Invoice PDF\" to Documents/Invoices, signed in like the browser.",
    ),
    "Touch.Tap" to g(
        "Choose percent (works on every phone) or pixels.",
        "Type how far across and how far down to touch.",
        "Choose tap, long press or double tap.",
        example = "Tap at (50 %, 90 %) touches the middle of the bottom of the screen, where many apps have their main button.",
    ),
    "Touch.Swipe" to g(
        "Choose a direction (up, down, left, right), or exact start and end places.",
        example = "Swipe left to go to the next photo; Swipe up to scroll a feed.",
    ),
    "Touch.Pinch" to g(
        "Choose zoom in or out, and where.",
        example = "In Maps: Pinch to zoom in at (50 %, 50 %) to look closer at the middle of the map.",
    ),
    "Touch.TapText" to g(
        "Type the words the screen shows.",
        "Choose exactly these words, or words that contain them.",
        example = "Tap the words \"Allow\" on a pop-up, in any app, without picking an element first.",
    ),
    "Touch.Type" to g(
        "First put the cursor in a field (tap it).",
        "Type the text; choose to add at the end or replace.",
        example = "Tap UI element 'Message' → Type text \"On my way!\" and press Enter.",
    ),
    "Touch.PressKey" to g(
        "First put the cursor in a field.",
        "Choose the key: Enter, Backspace, clear, select all, copy, cut or paste.",
        example = "Press Select all, then Copy, to copy what a field says.",
    ),
    "Touch.BlockTouches" to g(
        "Add Block touches before steps that use the screen, and Allow touches after.",
        example = "Block touches → fill a long form in another app → Allow touches. Your pocket can't tap by mistake.",
        tip = "Touches always come back when the flow ends or you press Stop.",
    ),
    "Touch.WaitVolumeKey" to g(
        "Add it where the flow should pause for you.",
        "Press Volume up or down to go on; KeyPressed says which.",
        example = "Wait for volume button → If %KeyPressed% = Up → send the message, else skip it.",
    ),
    "Trigger.Notification" to g(
        "Pick the app (or leave it empty for any app).",
        "Optionally type words the title or text must contain.",
        "The flow starts by itself; %Trigger.Title%, %Trigger.Text% and %Trigger.Amount% tell what arrived.",
        example = "From your payment app, text contains \"received\" → the flow writes %Trigger.Amount% and %Trigger.Title% to a CSV file of payments.",
        tip = "For chat apps, the title is usually the contact or group name and the text is the message.",
    ),
    "Trigger.Sms" to g(
        "Optionally type the sender (like HDFCBK) and words the message contains.",
        example = "From \"HDFCBK\", text contains \"debited\" → note %Trigger.Amount% in your expenses sheet.",
    ),
    "Trigger.AppOpened" to g(
        "Pick the app to watch.",
        example = "When the video app opens → Set volume (media) to 30 %.",
    ),
    "Trigger.Schedule" to g(
        "Choose once, every few minutes, every day, or chosen days.",
        "Type the time in 24-hour form, like 07:30.",
        example = "Every day at 21:00 → Get saved value, back up a folder to a ZIP, and turn on Do Not Disturb.",
    ),
    "Trigger.Phone" to g(
        "Choose what should start the flow.",
        example = "When the charger is connected → Flashlight off, Keep screen on, open your podcast app.",
    ),
    "Trigger.WaitForNotification" to g(
        "Optionally pick the app and the words to wait for.",
        "%Notification.Code% gives a one-time code (OTP) from the message.",
        example = "Click \"Send OTP\" on a web page → Wait for notification from Messages → Fill \"OTP\" with %Notification.Code%.",
    ),
    "UI.TapImage" to g(
        "Pick the image to tap.",
        "Choose tap, long press or double tap.",
        example = "Tap image 'Play icon' in an app whose buttons have no text.",
    ),
    )
}
