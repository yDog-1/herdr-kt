<!DOCTYPE html>
<html lang="en">
<head>
  <meta charset="utf-8">
  <meta name="viewport" content="width=device-width, initial-scale=1">
  <title>${pageName} | herdr-kt API reference</title>
  <@template_cmd name="pathToRoot">
    <link rel="stylesheet" href="${pathToRoot}styles/reference.css">
  </@template_cmd>
</head>
<body>
  <nav aria-label="API navigation">
    <@template_cmd name="pathToRoot">
      <a href="${pathToRoot}index.html">herdr-kt API reference</a>
    </@template_cmd>
  </nav>
  <main>
    <@content/>
  </main>
</body>
</html>
