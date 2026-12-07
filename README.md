# HBoard

Teclado Android focado em **precisão para escrever**, com digitação no estilo Gboard, personalização no estilo Samsung, **área de transferência estilo Samsung** e **Gemini** embutido.

## Instalar pelo Obtainium (atualizações automáticas)

1. Instale o [Obtainium](https://github.com/ImranR98/Obtainium).
2. Abra no celular: `obtainium://add/https://raw.githubusercontent.com/rafaelpalvador/hboard/main/apk/HBoard.apk`
   (ou, no Obtainium, toque em **Adicionar app** e cole `https://raw.githubusercontent.com/rafaelpalvador/hboard/main/apk/HBoard.apk`).
3. Toque em **Adicionar** e depois em **Instalar**. Quando o APK do repositório mudar, o Obtainium oferece a atualização.

As versões novas chegam pelas [Releases](https://github.com/rafaelpalvador/hboard/releases). Para publicar uma: aba **Actions** → **Publicar release (Obtainium)** → **Run workflow**. A automação compila o APK e cria a release `vX.Y.Z` com a versão do `app/build.gradle.kts`.

## Instalar manualmente

1. Baixe o APK: [`apk/HBoard.apk`](apk/HBoard.apk).
2. Abra o arquivo no celular e permita "instalar apps desconhecidos" se o Android pedir.
3. Abra o app **HBoard** e siga os 3 passos no topo:
   1. **Ativar o HBoard** na lista de teclados.
   2. **Escolher o HBoard** como teclado atual.
   3. **Permitir o microfone** (só se for usar o ditado por voz).
4. Use o campo "Toque aqui para testar o teclado" para experimentar.

Requer Android 8.0 ou superior.

## Precisão e Predição

- **Teclas inteligentes com contexto:** enquanto você digita, a área de toque das letras mais prováveis cresce (mesmo sem digitar acentos e considerando as próximas palavras previstas). Um toque na borda entre duas teclas vai para a letra que forma a palavra certa.
- **Aprendizado supervisionado do seu toque:** mede o desvio real do seu polegar (com modelo elíptico horizontal/vertical) em relação à palavra **final aceita/corrigida** e compensa automaticamente.
- **Corretor espacial ultrarrápido (~5 ms, assíncrono):** considera onde você tocou, letras duplas omitidas (`helo` → `hello`, `necesario` → `necessário`), contrações (`dont` → `don't`), palavras hifenizadas PT-BR (`bem-vindo`, `segunda-feira`) e roda fora da thread principal para manter 120 FPS.
- **Modelo de linguagem contextual offline (dia 1):** bigramas, trigramas e frases *Smart Compose* pré-treinados em PT-BR e EN combinados com o seu aprendizado pessoal — prevê próximas palavras desde o primeiro uso (`"bom"` → `dia`, `"tudo"` → `bem`, `"como vai"` → `você`).
- **Divisão automática de palavras juntas (*Word Splitting*):** corrige espaços esquecidos ou trocados por teclas da fileira inferior (`tudobem` → `tudo bem`, `naosei` → `não sei`, `tudovbem` → `tudo bem`).
- **Correção retroativa no nível da frase:** ao digitar a próxima palavra, desambigua automaticamente homógrafos da palavra anterior (`ele esta aqui` → `ele está aqui`, `isso e muito` → `isso é muito`, `vou a praia` → `vou à praia`, `your welcome` → `you're welcome`) — sempre desfazível com ⌫.
- **Acentos automáticos:** "nao" vira "não", "voce" vira "você" e "tambem" vira "também", com 0% de palavras certas "estragadas".
- **Desfazer a correção:** apertar ⌫ logo depois de uma correção (espaço, pontuação ou retroativa) devolve o que você digitou e aprende a palavra.
- **Bilíngue inteligente:** PT e EN ao mesmo tempo com dicionários curados (sem poluição de inglês no dicionário PT), detectando automaticamente o idioma dominante da frase.
- **Swipe híbrido com DTW + cantos + âncoras:** tolera variações de velocidade, curvas fechadas e contrações (`don't`, `can't`).

Resultados dos testes automáticos (`PrecisionTest`), com toques simulados com erro em torno do centro das teclas:

| Cenário | Português | Inglês |
|---|---|---|
| Palavra final certa (ruído ~25% · hitbox inteligente) | 97,3% | 99,5% |
| Palavra certa entre as sugestões (top-3) | 99,0% | 100,0% |
| Digitação muito rápida (ruído ~35% · hitbox inteligente) | 88,0% | 90,7% |
| Palavra certa "estragada" pela correção | 0,0% | 0,0% |
| Latência média de busca (fora da UI thread) | 9,0 ms | 9,4 ms |
| Deslize: 1ª opção / entre as 3 opções | 91,3% / 97,5% | 90,8% / 98,0% |
| Deslize: latência média | 8,5 ms | 4,7 ms |

## Recursos

**Digitação (estilo Gboard)**
- Layout QWERTY com a tecla ampliada ao tocar e símbolos na pressão longa (q→1, a→@…)
- Acentos na pressão longa (á ã à â, é ê, ç…)
- Digitação por deslize (swipe) com rastro, DTW em banda e detecção de cantos
- Barra de sugestões expansível (`›` revela até 8 candidatos) + sugestão inline de emojis (ex.: digitar `coração`, `kkk`, `parabéns`, `fire`)
- Shift avançado: segurar Shift + digitar letra, deslizar do Shift até uma letra, dois toques ou pressão longa para Caps Lock
- Deslizar no espaço move o cursor; deslizar no ⌫ seleciona palavras para apagar
- Maiúscula automática, ponto com espaço duplo, divisão de palavras juntas e correção retroativa configuráveis
- Linha de números opcional, tecla Ç opcional
- Teclados próprios para números e telefone; @ e .com em campos de e-mail e URL
- Emojis com busca em português e inglês, recentes e tom de pele por emoji
- Ditado por voz (usa o reconhecimento de voz do Android e aprende palavras/sequências)
- Atalhos de texto (ex.: "end" vira o seu endereço)
- Edição de texto: setas, selecionar, copiar, recortar, colar, desfazer e refazer
- Modo uma mão (esquerda/direita) e teclado flutuante arrastável
- Barra de ferramentas recolhível e personalizável

**Toque e vibração**
- Vibração de precisão: em aparelhos com motor háptico moderno (Pixel, Galaxy S e a maioria dos topo de linha recentes), usa os "cliques" curtos do Android em vez de um zumbido
- Cada ação tem a sua sensação: letra, espaço, apagar, Enter, pressão longa, e microvibrações ao mover o cursor, apagar deslizando ou escolher acentos
- Vibração disparada no instante do toque, com intensidade ajustável e opção de "clique ao soltar"
- Modo "Padrão do sistema" para quem prefere a vibração calibrada pela fabricante
- Tecla que "afunda" ao tocar e volta suavemente; balão ampliado com animação

**Tamanho e posição**
- Modo **Redimensionar** (botão ⤢ → Redimensionar): arraste a borda de cima (altura), de baixo (espaço inferior), as laterais (largura) ou o meio (posição)
- Ajustes finos nas configurações: altura, margens, tamanho das letras e dos números, arredondamento e espaço entre teclas

**Área de transferência (estilo Samsung)**
- Histórico automático de textos e **imagens** copiados
- Cartões em grade; toque para colar
- **Fixar** itens (nunca são apagados)
- Seleção múltipla: colar vários de uma vez, fixar ou apagar
- Deslizar um cartão para apagar
- Busca no histórico
- Limite de itens e limpeza automática configuráveis
- Ignora senhas e conteúdo marcado como sensível
- Atalho para colar o que acabou de ser copiado na barra de sugestões

**Personalização (estilo Samsung)**
- Temas: claro, escuro, AMOLED, Material You (cores do papel de parede), **Liquid Glass** (vidro: desfoca o app por trás no Android 12+, reflexos nas teclas, brilho líquido no ponto do toque) e cores personalizadas
- Cor de destaque e imagem de fundo (com escurecimento)
- Bordas, opacidade, arredondamento e espaço entre teclas
- Tamanho da fonte e negrito
- Altura do teclado (também direto pelo botão "Modos")
- Teclado dividido (automático em paisagem e tablets)
- Som e vibração com volume, duração e intensidade

**Gemini (IA)**
- Corrigir, melhorar, deixar formal ou casual, resumir, expandir, adicionar emojis, traduzir (EN/PT/ES) e sugerir resposta
- "Pedir…": peça qualquer coisa por escrito
- Age sobre o texto selecionado ou sobre o campo inteiro; depois você escolhe Substituir, Inserir ou Copiar
- Precisa de uma chave gratuita: crie em <https://aistudio.google.com/apikey> e cole em **Configurações → Gemini (IA)**. O modelo padrão é `gemini-flash-latest` e pode ser trocado.

## Privacidade

- Tudo o que o teclado aprende (palavras, sequências, ajuste de toque) e o histórico da área de transferência ficam **somente no aparelho**.
- Campos de senha e modo anônimo não são aprendidos.
- O único acesso à internet é o do Gemini, e só quando você usa um botão do Gemini. O texto vai direto para a API do Google com a sua chave.

## Compilar

```bash
./gradlew assembleRelease          # APK em app/build/outputs/apk/release/
./gradlew testReleaseUnitTest      # testes de precisão
```

O APK é assinado com a chave `app/hboard-release.jks`, que fica no repositório para que as atualizações instalem por cima da versão anterior. Se quiser publicar o app, gere uma chave própria e não a versione.

## Créditos

- Frequência de palavras: [wordfreq](https://github.com/rspeer/wordfreq) (CC BY-SA 4.0)
- Dados de emoji: [Emojibase](https://emojibase.dev) (MIT)
