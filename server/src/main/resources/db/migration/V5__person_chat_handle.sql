-- How to reach a person in the team's work chat (WeCom, Feishu, DingTalk, Slack, Teams ...), so a lookup can end in a
-- direct message. Set by the person themselves, from the AI tool plugin or the web page.
alter table person add column chat_handle varchar(200);
