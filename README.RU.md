[![EN](https://user-images.githubusercontent.com/9499881/33184537-7be87e86-d096-11e7-89bb-f3286f752bc6.png)](https://github.com/r57zone/ShareFilesAndroid/) 
[![RU](https://user-images.githubusercontent.com/9499881/27683795-5b0fbac6-5cd8-11e7-929c-057833e01fb1.png)](https://github.com/r57zone/ShareFilesAndroid/blob/master/README.RU.md) 
# ShareFiles Android
Приложение для обмен файлами между Android и ПК, с помощью FTP.

[![Скриншоты](https://github.com/user-attachments/assets/f1d69149-52fd-4647-af24-83720ccdaebe)](https://github.com/user-attachments/assets/b29193c3-3392-430c-a400-e09bc6bf7d24)
![Виджет](https://github.com/user-attachments/assets/49857f62-600b-4d58-b10c-5eef79716b1f)
[![Проводник](https://github.com/user-attachments/assets/f8f35c0e-7699-43db-852b-cf3181a5de2f)](https://github.com/user-attachments/assets/8cbb646f-d711-49b6-9408-237c3465a155)

## Особенности
![flag-united-kingdom](https://github.com/user-attachments/assets/8c03c9b8-d154-466f-b9c4-6ea60278d537)
![flag-russia](https://user-images.githubusercontent.com/9499881/27683795-5b0fbac6-5cd8-11e7-929c-057833e01fb1.png)
![flag-china](https://github.com/user-attachments/assets/16848591-2baf-4300-893b-b95d5249a34e)
![flag-spanish](https://github.com/user-attachments/assets/a892b7ce-d83f-4914-9c54-9ba16c9c9e38)
![flag-brazil](https://github.com/user-attachments/assets/f2544579-81df-43b4-94c5-59c569828182)
![flag-french](https://github.com/user-attachments/assets/57f54331-32a3-4146-823c-4aa85a4c6669)
![flag-germany](https://github.com/user-attachments/assets/11066aa3-7c0d-4507-9df1-cad00fe53fad)
![flag-japan](https://github.com/user-attachments/assets/37cfc183-4de7-4d5a-a698-0da1286a6ee1)
![flag-egypt](https://github.com/user-attachments/assets/44399d0f-f05f-4d44-a4ab-13b6d7ded087)
![flag-saudi-arabia](https://github.com/user-attachments/assets/07d7d133-5a21-4bde-8c37-c1ef3772ac91)
![flag-united-arab-emirates](https://github.com/user-attachments/assets/81d3b610-a2f4-44c9-b2ad-20e4d7cfb2b2)
![flag-italy](https://github.com/user-attachments/assets/692490d6-bc53-446f-99b8-bf2becb8ec0d)
![flag-north-korea](https://github.com/user-attachments/assets/5b315a3d-6ce0-4cbb-b7a3-133ef2bcb2c5)
![flag-south-korea](https://github.com/user-attachments/assets/ed3d3778-9193-444a-85fd-ac5dd7bc91c6)
![flag-turkey](https://github.com/user-attachments/assets/e18e5455-7321-4632-bf3f-19921b42a7ce)

- Поддержка 12 языков интерфейса: английского, русского, китайского (упрощённого и традиционного), испанского, португальского (бразильского), французского, немецкого, японского, арабского, итальянского, корейского и турецкого.
- Автоматический запуск FTP-сервера при подключении к Wi-Fi.
- Поддержка авторизации по логину и паролю, а также анонимного доступа.
- Управление FTP-сервером с помощью виджета, имитирующего иконку приложения.
- Поддержка светлой и тёмной тем оформления.

## Настройка
1. Установите приложение и предоставьте ему доступ к файлам устройства.
2. (Рекомендуется) Закрепите за смартфоном постоянный локальный IP-адрес в настройках маршрутизатора. Для этого можно использовать привязку IP-адреса к MAC-адресу устройства.
3. Откройте приложение и запустите FTP-сервер.
4. Нажмите на адрес FTP-сервера в приложении, чтобы получить готовую ссылку для создания ярлыка Windows. С её помощью вы сможете открывать файлы смартфона непосредственно в Проводнике Windows.

   Также ярлык можно создать вручную:

   Нажмите правой кнопкой мыши на рабочем столе → **Создать → Ярлык** и укажите одну из следующих команд.

   **Для анонимного доступа:**
   ```cmd
   %windir%\explorer.exe ftp://192.168.0.101:3725/Podcasts/
   ```

   **Для доступа с авторизацией:**
   ```cmd
   %windir%\explorer.exe ftp://login:password@192.168.0.101:3725/Podcasts/
   ```

   Замените IP-адрес, порт, логин и пароль на значения, указанные в приложении.

5. Добавьте виджет приложения на главный экран смартфона для быстрого включения и выключения FTP-сервера.

## Загрузка
>Поддерживается Android 9+.

**[Загрузить](https://github.com/r57zone/ShareFilesAndroid/releases)**

## Благодарности
- [Claude AI](https://claude.ai) - за помощь в написании.
- [ChatGPT](https://chatgpt.com) — за иконку.

## Обратная связь
`r57zone@gmail.com`